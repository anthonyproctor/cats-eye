package me.proctor.shieldplayer

import android.content.Context

/** Login and settings live only in this app's private SharedPreferences (backup is disabled in the manifest). */
object Prefs {
    private const val FILE = "login"
    private const val SETTINGS = "settings"

    fun load(ctx: Context): Credentials? {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val s = p.getString("server", null) ?: return null
        val u = p.getString("username", null) ?: return null
        val w = p.getString("password", null) ?: return null
        return Credentials(s, u, w)
    }

    fun save(ctx: Context, c: Credentials) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("server", c.server)
            .putString("username", c.username)
            .putString("password", c.password)
            .apply()
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** 1.23: Settings > Sports and scores > "Prefer US channels for US sports" (this TV; on unless turned off). */
    /** 1.27: Continue Watching on the home screen's Play Next row (this TV only). */
    fun playNext(ctx: Context): Boolean = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getBoolean("play_next", true)
    fun setPlayNext(ctx: Context, on: Boolean) { ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putBoolean("play_next", on).apply() }

    fun preferUsSports(ctx: Context): Boolean = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getBoolean("prefer_us_sports", true)
    fun setPreferUsSports(ctx: Context, on: Boolean) { ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putBoolean("prefer_us_sports", on).apply() }

    fun theme(ctx: Context): String? = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("theme", null)

    fun setTheme(ctx: Context, id: String) {
        ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putString("theme", id).apply()
    }

    /**
     * 1.17: true when this install signed in before Looks existed (decided once, on the first 1.17 start). Such an
     * install was on the old default layout, Glass, and keeps it until the viewer picks a Look (Looks.resolveLayout).
     */
    fun legacyInstall(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        if (!sp.contains("looks_legacy")) sp.edit().putBoolean("looks_legacy", load(ctx) != null).apply()
        return sp.getBoolean("looks_legacy", false)
    }

    /** True the first time it's asked for [key] on this TV, then false (one-time hints). */
    fun firstTime(ctx: Context, key: String): Boolean {
        val sp = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        if (sp.getBoolean(key, false)) return false
        sp.edit().putBoolean(key, true).apply()
        return true
    }

    /** 1.17 key hints: shown for the first [HINT_SESSIONS] app starts, then hidden unless turned back on. */
    const val HINT_SESSIONS = 3
    fun countSession(ctx: Context) {
        val sp = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        val n = sp.getInt("sessions", 0)
        if (n <= HINT_SESSIONS) sp.edit().putInt("sessions", n + 1).apply()
    }
    /** "auto" (first sessions only), "on" or "off". */
    fun hintMode(ctx: Context): String = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("hints", "auto") ?: "auto"
    fun setHintMode(ctx: Context, m: String) { ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putString("hints", m).apply() }
    fun hintsVisible(ctx: Context): Boolean = hintsVisible(hintMode(ctx), ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getInt("sessions", 0))
    fun hintsVisible(mode: String, sessions: Int) = when (mode) { "on" -> true; "off" -> false; else -> sessions <= HINT_SESSIONS }

    fun showAdult(ctx: Context) = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getBoolean("show_adult", false)

    fun setShowAdult(ctx: Context, show: Boolean) {
        ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putBoolean("show_adult", show).apply()
    }

    fun pinHash(ctx: Context): String? = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("pin_hash", null)

    /** Stores a salted hash of the PIN, never the PIN. */
    fun setPin(ctx: Context, pin: String) {
        val salt = java.util.UUID.randomUUID().toString()
        ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit()
            .putString("pin_salt", salt).putString("pin_hash", PinHash.hash(pin, salt)).apply()
    }

    fun checkPin(ctx: Context, pin: String): Boolean {
        val p = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        val salt = p.getString("pin_salt", null) ?: return false
        return p.getString("pin_hash", null) == PinHash.hash(pin, salt)
    }

    fun audioLanguage(ctx: Context): String? = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("audio_lang", null)
    fun subtitleLanguage(ctx: Context): String? = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("sub_lang", null)
    fun setTrackPrefs(ctx: Context, audio: String?, subtitle: String?) {
        ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().apply {
            if (audio != null) putString("audio_lang", audio)
            if (subtitle != null) putString("sub_lang", subtitle)
        }.apply()
    }

    /** "auto", "full" or "light". */
    fun performance(ctx: Context) = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("performance", "auto") ?: "auto"
    fun setPerformance(ctx: Context, v: String) { ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putString("performance", v).apply() }

    fun systemKeyboard(ctx: Context) = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getBoolean("system_keyboard", false)
    fun setSystemKeyboard(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putBoolean("system_keyboard", on).apply()
    }

    fun serverTimeZone(ctx: Context): String? = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getString("server_tz", null)
    fun setServerTimeZone(ctx: Context, tz: String) {
        ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putString("server_tz", tz).apply()
    }

    fun library(ctx: Context): KeyValue {
        val p = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
        return object : KeyValue {
            override fun get(key: String): String? = p.getString(key, null)
            override fun put(key: String, value: String) { p.edit().putString(key, value).apply() }
        }
    }
}
