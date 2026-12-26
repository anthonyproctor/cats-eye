package me.proctor.shieldplayer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 1.29 backstop (owner, after Wolf of Wall Street played silent): when no audio track can play here, even with the
 * software decoder, the viewer can hand the stream to another player on the TV. The URL is the one the player
 * already has in hand ([Player.currentMediaItem]); nothing new is built. It goes to Android as ACTION_VIEW, typed
 * as any video, through the system chooser, with the title where the receiving app reads one. The URL holds the login, so
 * it's never logged; it goes only to the app the viewer picks.
 */
object ExternalPlayer {
    const val LABEL = "Open in another player"
    const val NO_APP = "No other player on this TV can open this stream."
    const val NO_STREAM = "This stream can't be opened in another player."

    /** Only network streams go out (not the demo clip or a local file). */
    fun usable(uri: String?): Boolean = uri != null && (uri.startsWith("http://", ignoreCase = true) || uri.startsWith("https://", ignoreCase = true))

    /**
     * The view intent: [uri] unchanged, typed as any video, and the title under the extras players read (Intent.EXTRA_TITLE,
     * and "title" for MX Player, VLC, Just Player and Kodi's VIEW handler).
     */
    fun viewIntent(uri: String, title: String?): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(Uri.parse(uri), "video/*")
        title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_TITLE, it); putExtra("title", it) }
    }

    /**
     * Android TV's stand-in that answers every media intent with "no app" (seen on the garage Shield, 2026-12-11): it
     * isn't a player, so it doesn't count, and the chooser leaves it out.
     */
    const val TV_STUBS = "com.google.android.tv.frameworkpackagestubs"

    /** Apps other than Cats Eye (and the TV's stub) that would open [view]. */
    fun receivers(ctx: Context, view: Intent): List<String> = players(ctx.packageManager.queryIntentActivities(view, 0).map { it.activityInfo.packageName }, ctx.packageName)

    /** 1.48: whether [uri] can go out and an app here would take it. */
    fun takers(ctx: Context, uri: String?): Boolean = usable(uri) && receivers(ctx, viewIntent(uri!!, null)).isNotEmpty()

    /** The real players among [packages]. Pure. */
    fun players(packages: List<String>, self: String): List<String> = packages.filter { it != self && it != TV_STUBS }.distinct()

    /**
     * Hands [uri] to another player: null when the chooser is up, else a plain message to show. [before] runs only when
     * an app can take it, just before the chooser (the player saves its place and lets the stream go, so the other app
     * can use the account's one connection).
     */
    fun open(ctx: Context, uri: String?, title: String?, before: () -> Unit = {}): String? {
        if (!usable(uri)) return NO_STREAM
        val view = viewIntent(uri!!, title)
        if (receivers(ctx, view).isEmpty()) return NO_APP
        before()
        return try {
            val skip = ctx.packageManager.queryIntentActivities(view, 0).filter { it.activityInfo.packageName == TV_STUBS }
                .map { android.content.ComponentName(it.activityInfo.packageName, it.activityInfo.name) }.toTypedArray()
            ctx.startActivity(Intent.createChooser(view, LABEL).apply {
                if (skip.isNotEmpty()) putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, skip)
                if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            null
        } catch (_: ActivityNotFoundException) { NO_APP } catch (_: SecurityException) { NO_APP }
    }
}

/**
 * 1.29: every audio track in the picker, with its format and channels ("English, DTS 5.1"). A track that can't play
 * here stays in the list, muted and not pickable, with the reason. Pure, so the rows are tested (Release129Test).
 */
object AudioRows {
    const val CANT_PLAY = "can't play here"

    data class In(val language: String?, val label: String?, val mime: String?, val channels: Int, val playable: Boolean, val selected: Boolean)
    data class Row(val text: String, val playable: Boolean, val selected: Boolean, val reason: String?)

    fun channels(n: Int): String? = when {
        n <= 0 -> null
        n == 1 -> "mono"
        n == 2 -> "stereo"
        n == 6 -> "5.1"
        n == 8 -> "7.1"
        else -> "$n ch"
    }

    /** "English, DTS 5.1", "Commentary, AAC stereo", "Track 2, AC3". */
    fun label(t: In, index: Int): String {
        val base = TrackPrefs.label(t.language, t.label, 0, index)
        val fmt = listOfNotNull(AudioFormats.name(t.mime).takeIf { it != "unknown" }, channels(t.channels)).joinToString(" ")
        return if (fmt.isEmpty()) base else "$base, $fmt"
    }

    fun rows(tracks: List<In>): List<Row> = tracks.mapIndexed { i, t ->
        Row(label(t, i), t.playable, t.playable && t.selected, if (t.playable) null else CANT_PLAY)
    }
}

/**
 * 1.29: the audio problem card takes focus, so it's shown only when nothing else on screen holds it (an error card, the
 * Options panel, the Game Companion, a tray or pad). Otherwise the message is a toast, as before 1.29, and Options
 * still offers "Open in another player". Pure (Release129Test).
 */
object AudioCardRule {
    fun busy(vararg others: Boolean): Boolean = others.any { it }
}
