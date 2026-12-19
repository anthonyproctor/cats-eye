package me.proctor.shieldplayer.preview

import android.content.Context
import android.content.Intent
import me.proctor.shieldplayer.AccountInfo
import me.proctor.shieldplayer.Credentials
import java.io.File

/**
 * 1.37 "Look around first": the made-up catalog in release builds, for someone with no TV service login yet
 * (docs/design/spec.md "1.37"). Preview runs in a process of its own:
 *
 * - The sign-in screen's button leaves a one-time marker and restarts the app. The new process sees the marker in
 *   [CatsEyeApp] before anything else runs, turns [active] on, locks every Java socket ([NetGate.lockProcess]) and
 *   points the app's files, cache and settings at preview folders ([PreviewContext]).
 * - "Sign in" restarts the app again, without the marker. Every start that isn't a preview wipes the preview folders
 *   and settings, so nothing from preview outlives it, and nothing from preview ever reaches the real store.
 *
 * It can't be reached by typing a server: [SERVER] is only honoured while [active], and [active] is only set from the
 * marker, which only the button writes.
 */
object Preview {
    /** The preview login's server. `.invalid` never resolves (RFC 2606), and it only means preview while [active]. */
    const val SERVER = "preview.invalid"
    const val USER = "preview"
    /** The folder (files, cache, no-backup) and the settings-name prefix that preview uses instead of the real ones. */
    const val DIR = "preview"
    const val PREFS_PREFIX = "preview__"
    /** The one-time marker the button leaves for the next process (in the real files folder; deleted on read). */
    private const val MARKER = "preview.next"

    @Volatile var active = false
        private set

    fun isPreview(server: String?): Boolean = active && server == SERVER

    val credentials: Credentials get() = Credentials(SERVER, USER, "preview")
    /** One connection, like a small real account; no server time zone (the TV's own is used). */
    val account = AccountInfo(maxConnections = 1, activeConnections = 0, status = "Active", timeZone = null)

    /**
     * Called once per process, first thing ([CatsEyeApp.attachBaseContext]). Returns the context the app should use:
     * a [PreviewContext] when the marker was there, else [base] (after wiping anything an earlier preview left).
     */
    fun onProcessStart(base: Context): Context {
        val marker = File(base.filesDir, MARKER)
        val wanted = marker.exists()
        runCatching { marker.delete() }
        wipe(base)
        if (!wanted) return base
        enter()
        return PreviewContext(base)
    }

    /** Turns preview on for this process: sockets locked first, so nothing can reach the network after this line. */
    internal fun enter() {
        NetGate.lockProcess()
        active = true
    }

    /** Tests only: preview on (with the socket lock) without a restart. */
    fun enterForTest() = enter()

    /** Tests only: preview off again, so a test doesn't depend on the order its class runs in (the socket lock stays). */
    fun resetForTest() { active = false; NetGate.refusals.clear() }

    /** Deletes every preview folder and setting under [base] (a real, unwrapped context). */
    fun wipe(base: Context) {
        val real = (base as? PreviewContext)?.baseContext ?: base
        listOf(real.filesDir, real.cacheDir, real.noBackupFilesDir).forEach { runCatching { File(it, DIR).deleteRecursively() } }
        prefsNames(real).forEach { runCatching { real.deleteSharedPreferences(it) } }
        // Second opinion #5: an exit in the middle of a settings write can leave "preview__x.xml.bak", which
        // deleteSharedPreferences doesn't take. Anything still there with the prefix goes by name.
        prefsFiles(real).forEach { runCatching { it.delete() } }
    }

    /** Every file in shared_prefs with the preview prefix (.xml, .xml.bak, anything else). */
    fun prefsFiles(base: Context): List<File> =
        File(base.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty().filter { it.name.startsWith(PREFS_PREFIX) }

    /** The preview settings present under [base] (names without ".xml" or ".xml.bak"). */
    fun prefsNames(base: Context): List<String> =
        prefsFiles(base).map { it.name.removeSuffix(".bak").removeSuffix(".xml") }.distinct()

    /** True when any preview folder or setting is left under [base]. */
    fun leftovers(base: Context): List<String> {
        val real = (base as? PreviewContext)?.baseContext ?: base
        return listOf(real.filesDir, real.cacheDir, real.noBackupFilesDir).map { File(it, DIR) }.filter { it.exists() }.map { it.path } +
            prefsFiles(real).map { it.name }
    }

    /** How the app restarts itself; tests replace it. */
    @Volatile var restarter: (android.app.Activity) -> Unit = { a ->
        a.startActivity(Intent(a, a.javaClass).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        a.finishAffinity()
        Runtime.getRuntime().exit(0)
    }

    /**
     * "Look around first": leave the marker in the real files folder, then start again as a preview. Fails closed
     * (second opinion #6): no marker (a full disk, say), no restart, and false so the button can say so; restarting
     * without it would only land back on the sign-in screen.
     */
    fun open(activity: android.app.Activity): Boolean {
        if (active) return false
        val marker = File(activity.applicationContext.filesDir, MARKER)
        if (!runCatching { marker.createNewFile() || marker.isFile }.getOrDefault(false)) return false
        restarter(activity)
        return true
    }

    /** "Sign in" from preview: start again as the real app (that start wipes everything preview wrote). */
    fun leave(activity: android.app.Activity) {
        if (!active) return
        restarter(activity)
    }
}
