package me.proctor.shieldplayer.sync

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AccountCheck
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.PhoneSignInServer
import me.proctor.shieldplayer.XtreamClient
import me.proctor.shieldplayer.cloud.CloudPace
import me.proctor.shieldplayer.cloud.CloudSync
import me.proctor.shieldplayer.cloud.TrustedClock
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/** One provider login in the shared pool. */
data class PoolLogin(val id: String, val label: String, val server: String, val username: String, val password: String) {
    fun creds() = Credentials(server, username, password)
    fun toMap() = mapOf("id" to id, "label" to label, "server" to server, "username" to username, "password" to password)

    companion object {
        fun from(m: Map<*, *>): PoolLogin? = PoolLogin(Json.s(m, "id") ?: return null, Json.s(m, "label") ?: "Login", Json.s(m, "server") ?: return null,
            Json.s(m, "username") ?: return null, Json.s(m, "password") ?: "")
        fun list(json: String?): List<PoolLogin> = (Json.parseObj(json)?.get("logins") as? List<*>)?.filterIsInstance<Map<*, *>>()?.mapNotNull { from(it) }.orEmpty()
    }
}

/** 1.17 revoke: the stream stops through StreamGate first, and the hub hears "released" only after that. */
object Revocation {
    /** Releases [slot] (no read or open works on it after this), waits up to [waitMs] for its open connections to
     *  close (the player stops them), then calls [release]. A TV that's already off the slot releases at once. */
    fun stopThenRelease(slot: me.proctor.shieldplayer.StreamSlot?, waitMs: Long = 1_500, release: () -> Unit) {
        if (slot != null) {
            slot.release()
            val until = System.currentTimeMillis() + waitMs
            while (slot.openCount() > 0 && System.currentTimeMillis() < until) Thread.sleep(20)
        }
        release()
    }
}

/** Decides whether a login is busy outside Cats Eye (another app or device), from the provider's own counts. */
object LeasePolicy {
    /** The provider host of a server address, lower case (no scheme, port or path). */
    fun hostOf(server: String?): String? = runCatching { java.net.URI(server?.trim()).host?.lowercase() }.getOrNull()

    fun pinMessage(code: String): String = when (code) {
        "wrong_pin" -> "That's not the household admin PIN."
        "no_pin_set" -> "No household admin PIN yet. The admin sets it with catseye settings admin-pin."
        "pin_admin_only" -> "Only the admin can set or change the household PIN (catseye settings admin-pin)."
        "pin_locked" -> "Too many wrong PINs. Try again in an hour, or use the catseye CLI."
        "bad_pin" -> "The PIN is 4 to 8 digits."
        "setup_expired" -> "The hour to make a PIN from this TV is over. On the hub, run catseye_hub.py code --setup and pair again, or use catseye settings admin-pin."
        "pin_exists" -> "The household already has a PIN. Change it with catseye settings admin-pin."
        "code_busy" -> "The hub is showing a code for the catseye tool or a hub move. Use that first, then try again."
        "name_taken" -> "Another TV already has that name."
        "unreachable" -> HubWords.DOWN + "."
        // Error copy rule: no raw code on screen, ever (1.38 review L2); unknown codes get the generic line.
        else -> GENERIC
    }

    const val GENERIC = "Something went wrong. Try again. If it keeps happening, use Report a problem in Settings > Advanced > Updates and help."
    /** 1.38 re-check R1: what a joining TV hears when the hub closed pairing, true for both kinds of hub. */
    const val PAIRING_CLOSED = "Too many wrong codes, so the hub closed pairing. On a Raspberry Pi or computer hub, run catseye_hub.py code to reopen it. On a TV that is the hub, press New code in its Settings > Hub and sync."
    /** A hub older than 1.38, or a TV's built-in hub, has no /v1/device/name: it answers not_found. */
    const val RENAME_UNSUPPORTED = "Your hub can't take a TV's name yet. If it's a Raspberry Pi or computer hub, run its installer again to update it."

    /** "Save name" (1.38 review L2): the hub's answer in plain words. */
    fun renameMessage(code: String): String = if (code == "not_found") RENAME_UNSUPPORTED else pinMessage(code)

    fun busyOutside(check: AccountCheck?): Boolean = check != null && check.authOk && check.active && check.activeConnections >= check.maxConnections

    const val MAX_SETTLE_MS = 10_000L

    /**
     * 1.30, 1.35: right after another holder let go of a login in a handover (the lease says settle_ms), the provider
     * may still count that holder's connection. Recheck every [stepMs] until the login reads free or [settleMs] has passed; the last
     * check is returned (still busy: the TV moves on to another login as before).
     */
    fun settle(settleMs: Long, first: AccountCheck?, check: () -> AccountCheck?, sleep: (Long) -> Unit, stepMs: Long = 1_000,
               alive: () -> Boolean = { true }): AccountCheck? {
        var c = first
        var waited = 0L
        while (busyOutside(c) && waited < settleMs.coerceIn(0, MAX_SETTLE_MS) && alive()) {
            sleep(stepMs); waited += stepMs
            c = check()
        }
        return c
    }

    /** How long a priority TV keeps claiming a pending lease: the lease TTL plus 15 s (60 s for the hub's 45 s). */
    fun handoverGiveUpMs(ttlMs: Long): Long = ttlMs.coerceIn(15_000, 120_000) + 15_000

    fun busyMessage(holders: List<String>): String {
        val names = holders.distinct()
        return if (names.isEmpty()) "Both streams are in use." else "Both streams are in use (${names.joinToString(" and ")})."
    }
}

/**
 * Sync for the whole app process: the device's record store, its hub (none, another device, or this device),
 * the background sync loop, mDNS (address discovery only: an address is used only after it proves it holds this
 * device's key), the login pool and stream leases. The app keeps working without a hub.
 */
class SyncManager private constructor(private val ctx: Context) {
    companion object {
        @Volatile private var instance: SyncManager? = null
        fun get(ctx: Context): SyncManager = instance ?: synchronized(this) { instance ?: SyncManager(ctx.applicationContext).also { instance = it } }
        const val SERVICE = "_catseye._tcp."
        /** 1.39 second opinion Q1-3: hubs kept from mDNS (all listed in the guide's Join step). */
        const val MAX_FOUND = 32
        /** 1.37: what Settings > Hub and sync says in preview, where there's no hub. */
        const val PREVIEW_NO_HUB = "Hub and sync are off in preview. Sign in to set them up."
        const val NOTE = "Sync only works while your hub device is on. If it's off, this device keeps working and catches up later."
        const val PORT = 8765
        /**
         * 1.50: whether the app looks for hubs as it opens. A TV on a hub does. One that isn't looks too (an invite waits for
         * it), but not from Android 17 on, where looking opens a system box, "Choose a device to connect", that nobody
         * asked for: there it waits for "There are more TVs", "Use my home hub", or Settings > Hub and sync ([lookForHubs]).
         */
        fun lookAtStart(mode: Mode, sdk: Int): Boolean = mode != Mode.NONE || sdk < 37
        /** 1.50: how the handle of a stream that started without the hub begins. */
        private const val AWAY = "away-"
        const val MAIN_TV_TIP = "Is this the main TV? Settings > Hub and sync > Streams on this TV."
    }

    enum class Mode { NONE, CLIENT, SELF }
    data class Status(val text: String, val ok: Boolean, val lastSync: Long, val pending: Int)
    data class Found(val name: String, val url: String, val hubId: String?, val replaces: String?)

    private val sp = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val vault = LocalVault(ctx)
    /** Long-lived work never takes the app down: a failure is logged (redacted) and the loop carries on. */
    private val crashGuard = CoroutineExceptionHandler { _, e -> me.proctor.shieldplayer.ErrorLog.add("sync", e.javaClass.simpleName) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crashGuard)
    private val dir = File(ctx.filesDir, "sync").apply { mkdirs() }
    private val journal = Journal(dir)
    val deviceId: String = sp.getString("device_id", null) ?: newId(8).also { sp.edit().putString("device_id", it).apply() }

    var deviceName: String
        get() = sp.getString("device_name", null) ?: DeviceNames.default(systemDeviceName(), Build.MODEL, deviceId)
        set(v) { sp.edit().putString("device_name", HubCore.clean(v.trim())).apply() }

    /** The name set in the TV's own settings (Settings > Device Preferences > About > Device name), if any. */
    private fun systemDeviceName(): String? = runCatching {
        android.provider.Settings.Global.getString(ctx.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
    }.getOrNull()

    private var saveJob: Job? = null
    private var syncJob: Job? = null
    /** 1.51: the time things are stamped with: this TV's own clock exactly, unless Google Drive is on and somebody it can trust has said better. */
    private val trusted = TrustedClock(System::currentTimeMillis, android.os.SystemClock::elapsedRealtime, TrustedClock.FLOOR,
        lazy { runCatching { android.provider.Settings.Global.getLong(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }.getOrDefault(0) })
    val store = RecordStore(deviceId, clock = trusted::now, onChange = { scheduleSave(); onLocalChange() })

    var mode: Mode
        get() = runCatching { Mode.valueOf(sp.getString("mode", "NONE")!!) }.getOrDefault(Mode.NONE)
        private set(v) { sp.edit().putString("mode", v.name).apply() }
    var hubUrl: String? get() = sp.getString("hub_url", null); private set(v) { sp.edit().putString("hub_url", v).apply() }
    /** Kept in the Keystore vault, never in plain preferences. */
    private var creds: DeviceCreds?
        get() = Json.parseObj(vault.get("hub_creds"))?.let { m -> DeviceCreds(Json.s(m, "device_id") ?: return null, Json.s(m, "secret") ?: return null, Json.s(m, "hub_id") ?: "",
            Json.s(m, "sign_pub"), Json.s(m, "box_pub")) }
        set(v) {
            val was = hubId
            if (v != null && was != null && was != v.hubId && !pairingNow) cloud?.hubMoved(v.hubId) // before anybody can see the new one
            vault.put("hub_creds", v?.let { Json.obj("device_id" to it.deviceId, "secret" to it.secret, "hub_id" to it.hubId, "sign_pub" to it.signPub, "box_pub" to it.boxPub) })
            v?.let { hubId = it.hubId; sp.edit().putString("hub_fp", it.pin?.fingerprint).apply() }
        }
    /** A new pairing is being kept: another hub then is another household, not a move. */
    private var pairingNow = false
    /** After following a forwarding note or a new address: prove the hub there before anything else is sent. */
    private var needProve: Boolean get() = sp.getBoolean("need_prove", false); set(v) { sp.edit().putBoolean("need_prove", v).apply() }
    /** Who's watching on this device (profiles are shared; the choice is per device). */
    var currentProfile: String? get() = sp.getString("profile", null); set(v) { sp.edit().putString("profile", v).apply() }

    // ---------------------------------------------------------------- 1.48: this TV follows its person

    private fun movedProfiles(): Map<String, String> = Json.parseObj(sp.getString("moved_profiles", null))?.entries
        ?.mapNotNull { (a, b) -> if (a is String && b is String) a to b else null }?.toMap().orEmpty()

    /**
     * Joining a hub matched this TV's profiles to household ones: the choice of who's watching, and what's kept on this TV
     * only (channel edits, channel volumes), go along. Up to 1.47 the TV stayed on the old id, where nothing was left.
     */
    private fun followProfiles(moved: Map<String, String>) {
        // Somebody who's here isn't renamed: left behind when the app was closed on the way back to their first id.
        if (moved.isEmpty() && movedProfiles().keys.none { store.get("profile/$it")?.deleted == false }) return
        rememberMoved(moved)
        for ((from, to) in moved) { me.proctor.shieldplayer.ChannelEditStore.moveProfile(ctx, from, to); me.proctor.shieldplayer.AudioLevel.moveProfile(ctx, from, to) }
        followMoved()
    }

    /** [done]: the join is over, and who was renamed back isn't renamed any more. Until then both are remembered: the app may be closed before the store has it. */
    private fun rememberMoved(moved: Map<String, String>, done: Boolean = true) {
        val all = LinkedHashMap(movedProfiles() - moved.keys - (if (done) moved.values.toSet() else emptySet<String>())).apply { putAll(moved); if (done) keys.removeAll { store.get("profile/$it")?.deleted == false } }
        sp.edit().putString("moved_profiles", Json.obj(all.entries.toList().takeLast(50).map { it.key to it.value })).commit()
    }

    /** 1.51: [c] is about to join. It knows who was renamed before, and what it renames now is on flash first: the app may be closed at any moment of it. */
    private fun joining(c: SyncClient) {
        c.renamed = movedProfiles()
        c.onRename = { moved, lived ->
            val real = moved.filter { (a, b) -> a != b }
            if (real.isNotEmpty()) rememberMoved(real, done = false)
            whileCloudOff { CloudSync.movedWhileOff(it, real, me.proctor.shieldplayer.cloud.StoreLists(store), lived) }
        }
    }
    /** What Google Drive remembers on a TV where it's off now and was on once. */
    private fun whileCloudOff(f: (CloudSync.Kept) -> Unit) { if (cloud == null && File(ctx.filesDir, "cloud/state.json").isFile) runCatching { f(CloudSync.OnFlash(File(ctx.filesDir, "cloud"))) } }

    /** The profile in use, by its id after any match. */
    fun followMoved() {
        var id = currentProfile ?: return
        if (store.get("profile/$id")?.deleted == false) return
        val moved = movedProfiles()
        for (i in 1..10) { id = moved[id]?.takeIf { it != id } ?: break; if (store.get("profile/$id")?.deleted == false) break }
        if (id != currentProfile) currentProfile = id
    }

    /** Anything written under a matched profile's old id [from] (null: any of them) while the match was under way goes to the id it has now. */
    fun sweepMoved(from: String? = null) {
        for ((from, to) in movedProfiles().filterKeys { from == null || it == from }) if (store.get("profile/$from")?.deleted != false && store.live("p/$from/").isNotEmpty() && store.get("profile/$to")?.deleted == false) store.rekey("p/$from/", "p/$to/")
    }

    private fun lostProfiles(): Set<String> = sp.getStringSet("lost_profiles", null).orEmpty()
    /** The profile in use was removed: once somebody is picked, they're asked about what was added under it since ([leftovers]). */
    fun profileLost(id: String) { val l = lostProfiles(); if (id !in l) sp.edit().putStringSet("lost_profiles", l + id).apply() }

    /** How many titles and channels this TV added under a profile after it was removed, and nobody has been asked about yet. */
    fun leftovers(): Int = lostProfiles().sumOf { Leftovers.added(store, deviceId, it) }

    /** "Leave them": they stay stored under the removed profile, and aren't asked about again. */
    fun leaveLeftovers() = sp.edit().remove("lost_profiles").apply()

    /** "Add": and only then, they go to [to]. Never without the answer: they may be somebody else's. */
    fun adoptLeftovers(to: String): Int = lostProfiles().sumOf { Leftovers.adopt(store, deviceId, it, to) }.also { leaveLeftovers() }

    /** Old per-login data already moved into a profile on this device. */
    fun migrated(account: String) = sp.getBoolean("migrated_$account", false)
    fun markMigrated(account: String) { sp.edit().putBoolean("migrated_$account", true).apply() }
    var hubId: String? get() = sp.getString("hub_id", null); private set(v) { sp.edit().putString("hub_id", v).apply() }
    var hubName: String? get() = sp.getString("hub_name", null); private set(v) { sp.edit().putString("hub_name", v).apply() }
    /** The pinned hub key's fingerprint (v3); null until pairing has pinned one. */
    val hubFingerprint: String? get() = if (mode == Mode.SELF) loadCore().fingerprint else sp.getString("hub_fp", null)
    /** The built-in hub also answers on Tailscale (off by default: LAN only). */
    var hubOnTailscale: Boolean
        get() = sp.getBoolean("hub_tailscale", false)
        set(v) { sp.edit().putBoolean("hub_tailscale", v).apply(); if (mode == Mode.SELF) scope.launch { restartServer() } }

    val status = MutableStateFlow(Status("Not syncing: this device keeps everything itself.", true, 0, 0))
    /** 1.22 item 3: this TV is paired with a hub that didn't answer its last sync (cleared on the next good one). */
    val hubDown = MutableStateFlow(false)
    /** Review 1.22 B-S3: one sync missed, the quick second try pending: empty screens show a neutral "checking" state. */
    val hubChecking = MutableStateFlow(false)
    @Volatile var ioFails = 0
        private set
    /** Bumped when synced data changed underneath the app (the app re-reads its lists). */
    val dataVersion = MutableStateFlow(0)
    val discovered = MutableStateFlow<List<Found>>(emptyList())
    /** A lease this device couldn't keep (the hub let it go): the player stops and asks again. */
    val leaseLost = MutableSharedFlow<String>(extraBufferCapacity = 8)

    private var core: HubCore? = null
    private var server: MiniHttp? = null
    private var started = false
    @Volatile private var applyingRemote = false
    private val syncing = AtomicBoolean(false)
    private val again = AtomicBoolean(false)

    private fun newId(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- start

    @Synchronized fun start() {
        if (started) return
        started = true
        migrate()
        applyingRemote = true
        runCatching { journal.load(store) }
        applyingRemote = false
        if (sp.getBoolean("cloud_on", false)) runCatching { attachCloud()?.start() }
        // A sign-in with Drive off is one somebody never finished, or the 1.50 test's: forgotten, never used.
        else if (me.proctor.shieldplayer.cloud.CloudBuild.on) runCatching { cloudVault.forget(me.proctor.shieldplayer.cloud.GoogleSignIn.REFRESH); cloudEmail = null; ctx.deleteSharedPreferences("cloud_proof") }
        if (mode == Mode.SELF) rememberSelfId(creds?.deviceId)
        runCatching { recoverOldPool() }
        if (mode == Mode.SELF) runCatching { startSelfHub() } else runCatching { serveForwardingNote() }
        scope.launch { drainLeases() } // 1.35: leases a crash or force stop left behind go back first
        scope.launch {
            var lastGc = 0L
            var fails = 0
            while (true) {
                try {
                    if (mode != Mode.NONE) { if (syncNow()) fails = 0 else fails++ }
                    if (System.currentTimeMillis() - lastGc > 86_400_000L) { lastGc = System.currentTimeMillis(); store.gc() }
                } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e // C1: a cancelled loop ends
                } catch (e: Exception) { fails++; me.proctor.shieldplayer.ErrorLog.add("sync", e.javaClass.simpleName) }
                // Sleeps for the paced delay, or until something wakes it (joining a hub, the app coming back into use).
                // Review 1.22 B-S3: one quick second try 5 s after a first miss, so "Can't reach your home hub" shows within
                // seconds when it's true (and the Wi-Fi-waking grace still holds); B-S1: while it shows, at most 2 minutes apart.
                kotlinx.coroutines.withTimeoutOrNull(SyncPacing.nextDelay(mode != Mode.NONE, fails, System.currentTimeMillis() - lastActivity, ioFails, hubDown.value)) { wake.receive() }
            }
        }
        if (lookAtStart(mode, Build.VERSION.SDK_INT)) discover()
        refreshStatus()
        // 1.39 (living room, 12/18): at start, one quick hub check on a joined TV, so a saved address that went quiet
        // is replaced from mDNS before the first play, not after a profile is picked and a sync fails.
        if (mode == Mode.CLIENT) scope.launch {
            if (!proveSaved()) recoverHub() // N4: keeps the keys a hub with a new identity proves with
        }
    }

    /** 1.8 and earlier kept the login pool and a bearer token in plain preferences. */
    private fun migrate() {
        vault.migrate(sp, "pool", "pool")
        if (sp.contains("hub_token")) {
            sp.edit().remove("hub_token").apply()
            if (mode == Mode.CLIENT && creds == null) sp.edit().putBoolean("repair_needed", true).apply()
        }
        // v2 pairings pinned no hub key: they pair again (docs/design/pairing-v3.md, "Migration").
        if (mode == Mode.CLIENT && creds?.pin == null && !sp.getBoolean("repair_needed", false)) {
            creds = null; sp.edit().putBoolean("repair_needed", true).apply()
        }
        File(dir, "records.json").takeIf { it.isFile && Json.parseObj(it.readText())?.containsKey("cursors") == false }?.let { f ->
            // Old snapshot: one cursor for "the hub". Load it as is; cursors start over per hub (a full merge, nothing lost).
            runCatching { store.load(f.readText()); journal.compact(store) }
        }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch { delay(400); journal.flush(store) }
    }

    @Volatile private var lastActivity = System.currentTimeMillis()
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    /** The app is in use (a screen changed): sync at the normal pace again (now, if it had slowed down). */
    fun touch() {
        val now = System.currentTimeMillis()
        val idleFor = now - lastActivity
        lastActivity = now
        cloudPace.touched()
        awayYes.touched(now, idleFor, awayStreams.isNotEmpty())
        if (idleFor > 30 * 60_000L) wake.trySend(Unit)
        // Review 1.22 B-S1: while the hub is shown as down, a screen change asks again (at most once a minute), so the
        // badge clears on the first good sync after the hub is back.
        else if (hubDown.value && now - lastDownWake > 60_000L) { lastDownWake = now; wake.trySend(Unit) }
    }
    @Volatile private var lastDownWake = 0L

    /** Review 1.22 B-S1: any answer from the hub (a sync, a lease) means it's reachable. */
    fun hubAnswered() { hubAnswers.incrementAndGet(); hubLostAt = 0; awaySaid = false; awayYes.end(); awayNo = null; ioFails = 0; hubChecking.value = false; if (hubDown.value) hubDown.value = false }

    /** Review 1.22 B-S3: whether a sync is running now (Try again waits for it instead of reporting a miss). */
    val syncRunning: Boolean get() = syncing.get()
    /** Last good sync, in memory; written to flash at most every 15 minutes (it's only for the status line). */
    @Volatile private var lastSync = 0L
    private fun markSynced() {
        val now = System.currentTimeMillis(); lastSync = now
        if (now - sp.getLong("last_sync", 0) > 15 * 60_000L) sp.edit().putLong("last_sync", now).apply()
    }
    private fun lastSyncAt() = maxOf(lastSync, sp.getLong("last_sync", 0))

    private fun onLocalChange() {
        if (cloud?.writing == true) return // nobody's using the TV for that; it says itself when the hub should hear
        lastActivity = System.currentTimeMillis()
        if (applyingRemote || mode == Mode.NONE) return
        wakeSync()
    }
    /** A sync a moment from now; asked again before that, it waits a moment more. */
    private fun wakeSync() {
        if (mode == Mode.NONE) return
        syncJob?.cancel()
        syncJob = scope.launch { delay(2_000); syncNow() }
    }

    // ---------------------------------------------------------------- 1.51: Google Drive (off until a household turns it on)

    /** The one vault for whatever is signed in to Google: two could each make this TV's first key, and one would be lost. */
    internal val cloudVault: me.proctor.shieldplayer.cloud.CloudVault by lazy { me.proctor.shieldplayer.cloud.TvVault(vault) }
    /** What's going on on this TV, for [cloud] to know when. Told whether it's on or not; nobody listens while it's off. */
    val cloudPace = CloudPace(android.os.SystemClock::elapsedRealtime)
    private val cloudNow = MutableStateFlow<CloudSync?>(null)
    /** Null while Google Drive is off, and then nothing on this TV is any different from a version without it. */
    var cloud: CloudSync? get() = cloudNow.value; private set(v) { cloudNow.value = v }
    /** [cloud], for a screen to watch. */
    val cloudChanges: kotlinx.coroutines.flow.StateFlow<CloudSync?> get() = cloudNow
    /** Where the copy is; null when this build can't use Google. Tests keep one in memory here. Given what to tell the time to. */
    @Volatile @androidx.annotation.VisibleForTesting internal var cloudStoreFor: ((Long, Long) -> Unit) -> me.proctor.shieldplayer.cloud.CloudStore? = { onTime ->
        if (!me.proctor.shieldplayer.cloud.CloudBuild.on) null else me.proctor.shieldplayer.cloud.CloudBuild.http(onTime).let { http ->
            val signIn = me.proctor.shieldplayer.cloud.GoogleSignIn(me.proctor.shieldplayer.cloud.CloudBuild.id, me.proctor.shieldplayer.cloud.CloudBuild.secret, http, cloudVault, android.os.SystemClock::elapsedRealtime)
            me.proctor.shieldplayer.cloud.GoogleDrive(signIn, http)
        }
    }

    /** One at a time: turning on, turning off. Both wait for Google, so never on the main thread. */
    private val cloudTurn = java.util.concurrent.locks.ReentrantLock()
    private fun <T> cloudTurn(f: () -> T): T {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "not on the main thread" }
        cloudTurn.lock(); try { return f() } finally { cloudTurn.unlock() }
    }

    /** Holding [cloudTurn], or in [start], which is over before anything can turn Drive on or off. */
    private fun attachCloud(): CloudSync? {
        cloud?.let { return it }
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("cloud")) return null
        if (cloudStoreFor { _, _ -> } == null) return null // a build without the app ID: it stays as it was left
        val c = CloudSync(store, trusted, cloudPace, CloudSync.OnFlash(File(ctx.filesDir, "cloud")), me.proctor.shieldplayer.BuildConfig.VERSION_NAME, object : CloudSync.Host {
            override val hubId get() = if (mode == Mode.NONE) null else this@SyncManager.hubId
            override fun wakeSync() = this@SyncManager.wakeSync()
            override fun listsChanged() { dataVersion.update { it + 1 } }
            override fun keepStore() = journal.flush(store)
            override fun copyDeleted() { scope.launch { cloudOff(send = false); sp.edit().putBoolean("cloud_again", true).putBoolean("cloud_deleted", true).apply(); cloudDeleted.value = true } }
        }) { onTime -> cloudStoreFor(onTime)!! }
        cloud = c; store.onChanged = c::changed
        return c
    }
    private fun detachCloud() { val c = cloud; store.onChanged = null; cloud = null; c?.close() }

    /**
     * Turns Google Drive on, for somebody here who has just signed in. Blocks, for Google.
     * [who] and [again]: see [CloudSync.turnOn]. Null: not in this build, or in the preview. A [me.proctor.shieldplayer.cloud.CloudError] means it's still off.
     */
    fun cloudOn(who: me.proctor.shieldplayer.cloud.People? = null, again: Boolean = false, stopped: () -> Boolean = { false }): CloudSync.On? = cloudTurn {
        val had = cloud != null
        val c = attachCloud() ?: return@cloudTurn null
        val r = try { c.turnOn(who, again, stopped) } catch (e: Exception) { if (!had) detachCloud(); throw e }
            catch (e: OutOfMemoryError) { if (!had) detachCloud(); throw me.proctor.shieldplayer.cloud.CloudError.NoMemory() }
        if (r != CloudSync.On.ON) { if (!had) detachCloud() } else { sp.edit().putBoolean("cloud_on", true).remove("cloud_again").remove("cloud_deleted").apply(); cloudDeleted.value = false; if (!had) c.start() }
        r
    }

    /** Off on this TV; it keeps its lists, and the other TVs go on. Blocks. [send]: what still waits here goes along first, if Google answers. */
    fun cloudOff(send: Boolean = true) {
        // Somebody still turning it on is waiting for Google: not any more.
        val c = cloud
        if (c == null) cloudTurn { off(send) } else { check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "not on the main thread" }; c.hurry { cloudTurn.lock() }; try { off(send) } finally { cloudTurn.unlock() } }
    }
    /** Off because somebody deleted the copy on another TV: Settings says so until it's set up again. */
    val cloudDeleted = MutableStateFlow(sp.getBoolean("cloud_deleted", false))
    /** The copy was deleted, here or there, and nobody has started over: setting it up here again does. */
    val cloudStartsOver: Boolean get() = sp.getBoolean("cloud_again", false)
    /** The account signed in to, to show the person; kept in the vault with the sign-in. */
    var cloudEmail: String?
        get() = cloudVault.get(me.proctor.shieldplayer.cloud.GoogleSignIn.ACCOUNT)
        set(v) { if (v != null) cloudVault.put(me.proctor.shieldplayer.cloud.GoogleSignIn.ACCOUNT, v) else cloudVault.forget(me.proctor.shieldplayer.cloud.GoogleSignIn.ACCOUNT) }

    /** What this TV remembers of its copy, also while Drive is off. [account]: [CloudSync.fingerprint], or "" before the first time. */
    class CloudMemory(val account: String, /** On another hub than when Drive was last turned on here, or was once: maybe another household's. */ val apart: Boolean, val people: me.proctor.shieldplayer.cloud.People)
    /** Reads flash. */
    fun cloudMemory(): CloudMemory = whileCloudOff { CloudSync.joinedWhileOff(it, me.proctor.shieldplayer.cloud.StoreLists(store)) }.let { cloud?.let { it.run(); it.book } ?: me.proctor.shieldplayer.cloud.CloudBook.from(CloudSync.OnFlash(File(ctx.filesDir, "cloud")).book()) }.let { b ->
        val h = if (mode == Mode.NONE) "" else hubId.orEmpty()
        CloudMemory(b.boundAccount, b.apart || b.boundAccount.isNotEmpty() && h != b.boundHub && h != b.nextHub, b.people)
    }
    val onHub: Boolean get() = mode != Mode.NONE

    /**
     * Takes the household's copy away, for every TV, and turns Drive off here. Blocks. A CloudError: it isn't all gone, Drive is still on here, and doing it again
     * goes on with it. [mark] false: what this TV has just saved in an account that wasn't theirs; nothing is left there.
     */
    fun cloudDelete(mark: Boolean = true) = cloudTurn {
        val c = cloud ?: return@cloudTurn
        c.deleteCopy(mark)
        off(send = false)
        if (mark) sp.edit().putBoolean("cloud_again", true).apply()
    }

    private fun off(send: Boolean) {
        sp.edit().remove("cloud_on").apply() // first: an app closed halfway through is off
        try { cloud?.turnOff(send) } finally {
            detachCloud()
            cloudVault.forget(me.proctor.shieldplayer.cloud.GoogleSignIn.REFRESH); cloudVault.forget(me.proctor.shieldplayer.cloud.GoogleSignIn.ACCOUNT)
        }
    }

    private val coreTransport = HubTransport { m, p, b, h -> core?.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getLoopbackAddress()) ?: throw IOException("hub stopped") }

    /**
     * 1.9 Game Companion Bets or Fantasy from a Pi hub's feeds: the snapshot decrypted for this device, or null when
     * this TV isn't on a Pi hub, isn't allowed, or the hub has none. Never cached on disk.
     */
    fun feed(kind: String): Map<*, *>? = feedAnswer(kind).first

    /**
     * 1.34 (review N1, N2): [feed] with how it went, so a TV can tell "the hub said no" (no hub, not allowed, none
     * configured: REFUSED) from "the hub didn't answer" (DOWN, back off and keep the last answer for a while).
     */
    fun feedAnswer(kind: String): Pair<Map<*, *>?, me.proctor.shieldplayer.game.FantasyFeed.Outcome> {
        val no = null to me.proctor.shieldplayer.game.FantasyFeed.Outcome.REFUSED
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("hub-feed")) return no // 1.37: no Fantasy or Bets in preview
        if (mode != Mode.CLIENT || kind !in setOf("bets", "fantasy")) return no
        if (kind == "bets" && !me.proctor.shieldplayer.Prefs.betting(ctx).householdBets) return no // 1.46: betting is off here: never asked for
        val c = client() ?: return no
        return try {
            val s = c.signed("GET", "/v1/feeds/$kind")
            s.decrypt(Json.s(s.m, "data_enc"))?.let { mapOf("stale" to (s.m["stale"] == true), "data" to it) to me.proctor.shieldplayer.game.FantasyFeed.Outcome.OK } ?: no
        } catch (e: HubRefused) { null to me.proctor.shieldplayer.game.FantasyFeed.refusal(e.status, e.signed) }
        catch (e: IOException) { null to me.proctor.shieldplayer.game.FantasyFeed.Outcome.DOWN }
    }

    private fun client(): SyncClient? {
        val c = creds ?: return null
        return when (mode) {
            Mode.NONE -> null
            Mode.CLIENT -> hubUrl?.let { SyncClient(store, transportFor(it), c, trusted::now).apply { contact = contactAt(it); cloud = this@SyncManager.cloud?.hub } }
            Mode.SELF -> SyncClient(store, coreTransport, c, trusted::now).apply { cloud = this@SyncManager.cloud?.hub }
        }
    }

    /** 1.50: the hub proves itself before it's sent anything that says what's watched here, after a network change or a failed contact. */
    private val contact = HubContact({ lanAddressFor()?.hostAddress })
    /** This TV's address on its network (tests change networks here). */
    @Volatile @androidx.annotation.VisibleForTesting internal var lanAddressFor: () -> InetAddress? = { PhoneSignInServer.lanAddress() }
    private fun contactAt(url: String) = object : SyncClient.Contact {
        override fun needsProof() = contact.needsProof(url)
        override fun proved() { contact.proved(url); if (hubSaidNo) hubSaidNo = false }
        override fun lost() = contact.lost(url)
        // Remembered for as long as the hub is away, so it has to be ours that said it: another household's hub answers the same.
        override fun refused(code: String?): Boolean {
            if (hubSaidNo || (code != "unauthorized" && code != "unknown_device")) return true
            val said = runCatching { Json.s(SyncClient(store, transportFor(url), null).hello(), "hub_id") }.getOrNull()
            if (said == null || said != hubId) return false
            hubSaidNo = true
            return true
        }
    }

    // ---------------------------------------------------------------- sync

    /** One sync at a time; a request while one runs makes it go round once more instead of piling up threads. */
    fun syncNow(): Boolean {
        if (!syncing.compareAndSet(false, true)) { again.set(true); return false }
        try {
            var ok: Boolean
            var rounds = 0
            do { again.set(false); ok = syncOnce() } while (again.get() && ++rounds < 3)
            return ok
        } finally { syncing.set(false) }
    }

    private fun syncOnce(): Boolean {
        if (sp.getBoolean("repair_needed", false)) {
            status.value = Status("Your hub was upgraded. Pair this TV again in Settings > Hub and sync.", false, lastSyncAt(), store.dirtyCount()); return false
        }
        if (sp.getBoolean("join_pending", false)) {
            status.value = Status("Pick which household profile is yours to finish joining.", false, lastSyncAt(), store.dirtyCount()); return false
        }
        val c = client() ?: return false
        return try {
            if (needProve) { c.prove(); needProve = false }
            applyingRemote = true
            // 1.50: also when it was cut off after a part that changed something: that part is kept, and isn't sent again.
            try { c.sync(); if (cloud != null && store.dirtyCount() > 0) again.set(true) } // 1.51: what Google Drive's engine made of the answer goes in one more round
            finally { applyingRemote = false; if (c.brought > 0) dataVersion.value++; cloud?.hubDone() }
            c.creds?.let { if (it != creds) creds = it }
            if (System.currentTimeMillis() - pulledAt > 10 * 60_000L) pullFromHub(c)
            // 1.46: the hub's copy is here now. Settled at the next sync, once the record is known to be kept.
            if (me.proctor.shieldplayer.Prefs.keepsTeamsBefore146(ctx) && Teams.adopt(store)) me.proctor.shieldplayer.Prefs.setTeamsSettled(ctx)
            markSynced()
            hubAnswered()
            rememberHub(hubUrl) // 1.39.2: an address that just proved itself (written only when new)
            refreshStatus()
            true
        } catch (m: HubMoved) {
            // Signed by our hub and checked to be a home-network address; the new hub must still prove itself.
            hubUrl = m.url; needProve = true; again.set(true)
            rememberHub(m.url) // 1.39.2 item 4: an address our hub gave; it still proves before use
            status.value = status.value.copy(text = "Your hub moved. Following it…")
            false
        } catch (e: HubUntrusted) {
            status.value = Status(if (e.message == SyncClient.OTHER_HUB) "Another hub is at your hub's address. If you set up a new one, pair this TV again in Settings."
                else "Something at your hub's address didn't prove it's your hub, so nothing was sent to it.", false, lastSyncAt(), store.dirtyCount())
            missed() // 1.50: our hub isn't there either way
            repointFromDiscovery()
            false
        } catch (e: IOException) {
            status.value = Status(HubWords.DOWN + ". This TV keeps working and catches up later.", false, lastSyncAt(), store.dirtyCount())
            missed()
            repointFromDiscovery()
            false
        } catch (e: HubRefused) {
            hubAnswered() // review 1.22 #10: it answered (and refused): not "can't reach"
            status.value = Status(if (e.status == 413) "Your hub wouldn't take that much at once. This TV keeps everything and tries again."
                else if (e.status == 401) "This device isn't paired with the hub any more. Pair again in Settings." else "The hub refused the sync (error ${e.status}).", false, lastSyncAt(), store.dirtyCount())
            false
        }
    }

    /** Garage pass 1.22: one failed sync right after the TV wakes (Wi-Fi still coming up) isn't "down"; two in a row are. */
    private fun missed() { if (mode == Mode.CLIENT) { ++ioFails; if (ioFails >= 2) { hubDown.value = true; hubChecking.value = false } else hubChecking.value = true } }

    fun refreshStatus() {
        val last = lastSyncAt()
        val ago = if (last == 0L) "not yet" else ((System.currentTimeMillis() - last) / 1000).let { if (it < 90) "$it s ago" else "${it / 60} min ago" }
        status.value = when (mode) {
            Mode.NONE -> Status("Not syncing: this device keeps everything itself.", true, last, 0)
            Mode.CLIENT -> Status("Synced $ago with ${hubName ?: "your hub"}.", true, last, store.dirtyCount())
            Mode.SELF -> Status("This device is the hub (${core?.deviceList()?.size ?: 0} devices paired). Synced $ago.", true, last, store.dirtyCount())
        }
    }

    // ---------------------------------------------------------------- pairing and hub roles

    sealed interface PairResult {
        /** [canShare]: this TV has logins of its own; uploading them is a separate question. */
        data class Done(val canShare: Boolean) : PairResult
        data class Ask(val plan: ProfileMerge.Plan, val names: Map<String, String>) : PairResult
        /**
         * 1.51: Google Drive is on, and this hub isn't the one its copy belongs to. Nothing has been merged: [names]' lists would mix with this home's,
         * which only somebody here can say yes to ([finishJoin]'s sameHome).
         */
        data class OtherHome(val names: List<String>) : PairResult
        /** [err]: the 1.39 error table's words for it (the guide shows these; [message] is the one-line form). */
        data class Failed(val message: String, val err: me.proctor.shieldplayer.SetupCopy.Err? = null) : PairResult {
            constructor(err: me.proctor.shieldplayer.SetupCopy.Err) : this(me.proctor.shieldplayer.SetupCopy.line(err), err)
        }
    }

    @Synchronized private fun joined(info: PairInfo, url: String?) {
        // 1.38: nothing syncs until the join's profile question is answered (finishJoin clears it), so a local profile
        // can't reach the household while the viewer is still choosing (12/13: a stray "Me").
        sp.edit().putBoolean("join_pending", true).commit()
        pairingNow = true
        try { creds = info.creds } finally { pairingNow = false }
        hubUrl = url; hubName = info.hubName; mode = Mode.CLIENT; needProve = false; hubSaidNo = false
        url?.let { sp.edit().putString("last_hub_url", it).apply(); contact.proved(it) } // pairing proves the hub too
        rememberHub(url)
        wake.trySend(Unit)
        sp.edit().remove("repair_needed").apply(); pulledAt = 0
    }

    /** Pair with a hub at [url] (an address on the home network); local data merges in (profiles by name; ambiguous ones are asked). */
    fun pair(url: String, code: String, name: String? = null): PairResult = try {
        val u = url.trim().trimEnd('/').let { if ("://" in it) it else "http://$it" }
        if (url.isBlank()) PairResult.Failed(me.proctor.shieldplayer.SetupCopy.NO_HUB)
        else if (!HubNet.privateUrl(u)) PairResult.Failed(me.proctor.shieldplayer.SetupCopy.NOT_HOME)
        else {
            val c = SyncClient(store, transportFor(u), null, trusted::now)
            // 1.39 second opinion Q1-5: the guide's name goes out at pairing, and is kept here only once the hub took it.
            val info = c.pair(code, name ?: deviceName)
            if (info.role != "device") PairResult.Failed(me.proctor.shieldplayer.SetupCopy.WRONG_ROLE)
            else { if (name != null) deviceName = name; joined(info, u); finishJoin(c, null) }
        }
    } catch (e: HubUntrusted) {
        PairResult.Failed(me.proctor.shieldplayer.SetupCopy.UNTRUSTED)
    } catch (e: HubRefused) {
        // 1.39 error copy: never a raw status or code on screen (the old "The hub said no (403)" is gone).
        PairResult.Failed(me.proctor.shieldplayer.SetupCopy.forHubCode(e.code ?: if (e.status == 429) "too_many_attempts" else null, deviceName))
    } catch (e: IOException) {
        PairResult.Failed(me.proctor.shieldplayer.SetupCopy.unreachable(url))
    }

    // ---------------------------------------------------------------- invites (hub-initiated pairing, approved with the code this TV shows)

    data class InviteOffer(val url: String, val hubName: String, val fingerprint: String, val name: String? = null)

    /** An unpaired TV looks for an invite from a household hub (found by mDNS; home-network addresses only). */
    fun findInvite(now: Long = System.currentTimeMillis()): InviteOffer? {
        if (mode != Mode.NONE || !InviteSnooze.shouldAsk(sp.getLong("invite_snooze_until", 0), now)) return null
        // mDNS finds hubs; the last hub this TV used is tried too (an address only: the invite still needs the TV's code).
        for (u in (discovered.value.map { it.url } + listOfNotNull(sp.getString("last_hub_url", null))).distinct().filter { HubNet.privateUrl(it) }.take(6)) {
            // The admin may have invited this TV under its name from before 1.17 (the bare model): that still works.
            for (n in listOf(deviceName, Build.MODEL?.takeIf { it.isNotBlank() }).filterNotNull().distinct()) {
                val r = runCatching { SyncClient(store, HttpTransport(u), null).invites(n) }.getOrNull() ?: continue
                if (r.invite) return InviteOffer(u, r.hubName, r.fingerprint, n)
            }
        }
        return null
    }

    /** "Not now": ask again in 7 days. */
    fun snoozeInvite(now: Long = System.currentTimeMillis()) = sp.edit().putLong("invite_snooze_until", InviteSnooze.until(now)).apply()

    /** Join: the TV makes a code for the admin to approve with `catseye invite approve <code>`. */
    fun startInvite(o: InviteOffer): SyncClient.InviteTicket = SyncClient(store, HttpTransport(o.url), null).requestInvite(o.name ?: deviceName)

    /** Null while waiting for approval. On approval this TV joins (keeping everything it has); logins stay here unless shared. */
    fun pollInvite(o: InviteOffer, t: SyncClient.InviteTicket): PairResult? = try {
        val c = SyncClient(store, HttpTransport(o.url), null, trusted::now)
        c.pickupInvite(t)?.let { info ->
            joined(info, o.url)
            // 1.38: an open question is asked (never answered "new" for the viewer); the sync loop waits meanwhile.
            finishJoin(c, null)
        }
    } catch (e: HubUntrusted) {
        PairResult.Failed(e.message ?: "That hub didn't prove itself. Not joined.")
    } catch (e: HubRefused) {
        PairResult.Failed(when (e.code) {
            "invite_gone" -> "That invite expired. Ask for a new one."
            // P-M1: a code is good for one try. After a dropped or refused one, the TV makes a new code.
            "invite_spent", "wrong_code" -> "That code was used up. Ask for a new invite to get a new code."
            "pairing_closed" -> LeasePolicy.PAIRING_CLOSED
            else -> "The hub said no (${e.status})."
        })
    } catch (e: IOException) { null }

    private var lastStatus = ""
    private var lastStatusAt = 0L
    /** Reports what this TV is doing (screen and title) to the hub, when it changes or every 2 minutes. */
    fun reportStatus(screen: String, title: String?, profile: String?, version: String) {
        if (mode != Mode.CLIENT) return
        val key = "$screen|$title|$profile"
        val now = System.currentTimeMillis()
        if (key == lastStatus && now - lastStatusAt < 120_000) return
        lastStatus = key; lastStatusAt = now
        runCatching { client()?.status(screen, title, profile, version) }
    }

    /** 1.38: the profile question of a join that's still open (SetupServer and the TV both show it). */
    @Volatile var pendingAsk: PairResult.Ask? = null
    /** A join still waiting on its profile question (kept across restarts; the sync loop holds meanwhile). */
    val joinPending: Boolean get() = sp.getBoolean("join_pending", false)

    /** 1.51: the question of [PairResult.OtherHome], for the TV's own screen, wherever the join was started (the setup page has no say in it). */
    val homeAsk = MutableStateFlow<PairResult.OtherHome?>(null)

    /**
     * Continue a join after the viewer answered the profile question ([choices]: local id -> remote id or "new").
     * [sameHome]: the answer to [PairResult.OtherHome]; false turns Google Drive off here first, and sends nothing there.
     */
    fun finishJoin(c0: SyncClient?, choices: Map<String, String>?, sameHome: Boolean? = null): PairResult {
        val c = c0 ?: client() ?: return PairResult.Failed("No hub")
        if (cloud?.anotherHome(hubId) == true) when (sameHome) {
            null -> return PairResult.OtherHome(Profiles(store).list().map { it.name }).also { homeAsk.value = it }
            true -> cloud?.sameHousehold()
            false -> cloudOff(send = false)
        }
        homeAsk.value = null
        applyingRemote = true
        c.cloud = cloud?.hub; joining(c)
        val plan = try { c.join { choices } } catch (e: Exception) { applyingRemote = false; return PairResult.Failed("Couldn't finish joining. Try again.") }
            finally { applyingRemote = false; followProfiles(c.mapped); whileCloudOff { CloudSync.joinedWhileOff(it, me.proctor.shieldplayer.cloud.StoreLists(store)) }; cloud?.hubDone() } // also when the join failed after moving them
        c.creds?.let { creds = it }
        dataVersion.value++
        if (plan != null) {
            val names = ProfileMerge.profilesIn(store.all() + c.peek()).associate { it.id to it.name }
            return PairResult.Ask(plan, names).also { pendingAsk = it }
        }
        pendingAsk = null
        sp.edit().remove("join_pending").apply()
        pullFromHub(c)
        markSynced()
        refreshStatus()
        sp.edit().putBoolean("main_tip_due", true).apply() // 1.17: one tip, once, if the house has no priority TV yet
        return PairResult.Done(canShare = localPool().isNotEmpty())
    }

    /** The separate, explicit choice after joining: put this TV's own logins in the household pool. */
    fun shareLocalLogins(): Int {
        val c = client() ?: return 0
        var n = 0
        for (l in localPool()) if (runCatching { c.addLogin(l) }.isSuccess) { rememberHubLogin(l.server, l.username); n++ }
        if (n > 0) { saveLocalPool(emptyList()); pullFromHub(c) }
        return n
    }

    private fun hubKey(): ByteArray {
        // Kept apart from the hub's state file, in no-backup storage.
        val f = File(ctx.noBackupFilesDir, "hub.key")
        if (!f.isFile) f.writeBytes(ByteArray(32).also { SecureRandom().nextBytes(it) })
        return f.readBytes()
    }

    private fun hubStateFile() = File(File(ctx.noBackupFilesDir, "hub").apply { mkdirs() }, "state.json")
    private var hubSaveJob: Job? = null
    private fun saveHubState(state: () -> String) {
        hubSaveJob?.cancel()
        hubSaveJob = scope.launch { delay(500); writeHubState(state) }
    }
    private val hubFileLock = Any()
    private fun writeHubState(state: () -> String): Boolean = synchronized(hubFileLock) {
        val tmp = File(hubStateFile().parentFile, "state.json.tmp"); tmp.writeText(state()); tmp.renameTo(hubStateFile())
    }

    /**
     * 1.48: Stop syncing on the hub TV brings the pool home. The logins used to stay behind in the hub's file, off this TV's
     * list. They're written to the vault and read back first, and only then taken out of the hub's file, so there's always
     * one good copy and never a spare one.
     */
    private fun takeLoginsHome(c: HubCore): Boolean {
        val (ours, theirs) = c.logins().partition { oursOrHousehold(it) }
        val pool = ours.mapNotNull { PoolLogin.from(it) }
        if (pool.isEmpty()) return true
        if (!vault.putNow("pool", poolJson(union(localPool(), pool)))) { me.proctor.shieldplayer.ErrorLog.add("sync", "logins not moved"); return false } // still in the hub's file
        c.setLogins(theirs.map(::fields))
        runCatching { writeHubState(c::stateJson) }
        return true
    }

    /** Not one another TV shared that nobody approved: it's that TV's, and it stays with the hub's file for when there's a hub again. */
    private fun oursOrHousehold(l: Map<*, *>): Boolean = Json.s(l, "shared_by").let { it == null || it == deviceId || it == creds?.deviceId || it in selfIds() }
    /** 1.48: the ids this TV has had on its own hub: becoming the hub a second time makes a new one, and its logins carry that. */
    private fun selfIds(): Set<String> = sp.getStringSet("self_hub_ids", null).orEmpty()
    private fun rememberSelfId(id: String?) { val l = selfIds(); if (id != null && id !in l) sp.edit().putStringSet("self_hub_ids", l + id).apply() }
    private fun fields(l: Map<*, *>): Map<String, Any?> = l.entries.associate { it.key.toString() to it.value }

    /** [a], and what [b] has that isn't in it (the same login may be under two ids). */
    private fun union(a: List<PoolLogin>, b: List<PoolLogin>): List<PoolLogin> =
        a + b.filter { x -> a.none { it.id == x.id || HubLogins.key(it.server, it.username) == HubLogins.key(x.server, x.username) } }

    /** Upgrade: a TV that stopped being the hub before 1.48 still has its logins in the hub's file. Once. */
    private fun recoverOldPool() {
        if (mode != Mode.NONE || sp.getBoolean("pool_home", false) || !hubStateFile().isFile) return
        val moved = Json.s(Json.parseObj(hubStateFile().readText()), "moved_to") != null // the new hub has them
        if (!moved && !takeLoginsHome(loadCore())) return
        // One left behind says another TV shared it (or this one, under an id from before 1.48 that nobody wrote down): it stays in the
        // hub's file, shows again when this TV is the hub, and is looked at again at the next start.
        if (moved || loadCore().logins().isEmpty()) sp.edit().putBoolean("pool_home", true).apply()
    }

    private fun loadCore(): HubCore = core ?: HubCore(sp.getString("own_hub_id", null) ?: newId(8).also { sp.edit().putString("own_hub_id", it).apply() },
        deviceName, hubKey(), persist = ::saveHubState).also { h ->
        File(File(ctx.filesDir, "hub"), "state.json").takeIf { it.isFile }?.let { old -> old.renameTo(hubStateFile()) } // 1.8 kept it in backed-up storage
        hubStateFile().takeIf { it.isFile }?.let { h.loadState(it.readText()) }
        core = h
    }

    /** "This device is the hub": starts the built-in hub, seeds it with this device's data, keeps it reachable. */
    @Synchronized fun becomeHub(): Boolean {
        // 1.37 (second opinion #1): no hub in preview. Nothing is minted, nothing goes in the Keystore, no service starts.
        if (!hubAllowed("become-hub")) return false
        // This device handed the hub on earlier: start a fresh hub rather than reviving the forwarding note.
        if (core?.movedTo != null || (core == null && hubStateFile().isFile && Json.s(Json.parseObj(hubStateFile().readText()), "moved_to") != null)) {
            stopSelfHub(); core = null; hubStateFile().delete(); sp.edit().remove("own_hub_id").apply(); creds = null
        }
        val c = loadCore()
        val cr = creds
        if (mode != Mode.SELF || cr == null || cr.hubId != c.hubId) {
            // This device's own logins go into its own hub's pool.
            val local = localPool()
            val (ours, theirs) = c.logins().partition { oursOrHousehold(it) }
            val have = ours.mapNotNull { Json.s(it, "id") }.toSet()
            if (local.isNotEmpty() && have.isEmpty()) {
                c.setLogins(theirs.map(::fields) + local.map { it.toMap() })
                if (runCatching { writeHubState(c::stateJson) }.getOrDefault(false)) saveLocalPool(emptyList())
            } else if (local.any { it.id in have }) saveLocalPool(local.filter { it.id !in have }) // both have it: one copy is enough
            val (id, secret) = c.mintDevice(deviceName, "device", deviceId)
            rememberSelfId(id)
            cloud?.hubMoved(c.hubId) // this TV's own hub is the same home: said before there's a moment when it's on it and nobody knows
            creds = DeviceCreds(id, secret, c.hubId, c.signPub, c.boxPub)
            mode = Mode.SELF; hubName = deviceName; hubUrl = null; needProve = false
            wake.trySend(Unit)
            sp.edit().remove("repair_needed").apply()
            applyingRemote = true
            val sc = SyncClient(store, coreTransport, creds, trusted::now).also { it.cloud = cloud?.hub; joining(it) }
            runCatching { sc.join { null } }
            applyingRemote = false
            whileCloudOff { CloudSync.joinedWhileOff(it, me.proctor.shieldplayer.cloud.StoreLists(store)) }
            cloud?.hubDone()
            followProfiles(sc.mapped)
        }
        startSelfHub()
        return true
    }

    private fun startSelfHub() {
        if (!hubAllowed("self-hub")) return
        val c = loadCore()
        creds?.let { cr -> if (cr.pin == null && cr.hubId == c.hubId) creds = cr.copy(signPub = c.signPub, boxPub = c.boxPub) }
        c.onMoved = { url, id, secret, newHubId ->
            // Another hub took over: become a normal device of it. The server keeps answering "moved" (the
            // forwarding note) so other devices follow; the foreground service and mDNS stop.
            scope.launch {
                unregisterNsd(); runCatching { ctx.stopService(Intent(ctx, HubService::class.java)) }
                hubUrl = url; mode = Mode.CLIENT; hubName = "new hub"; needProve = true
                creds = if (id != null && secret != null) DeviceCreds(id, secret, newHubId ?: "") else null
                if (creds == null) sp.edit().putBoolean("repair_needed", true).apply()
                syncNow()
            }
        }
        if (server == null) { restartServer(); registerNsd() }
        runCatching { ctx.startForegroundService(Intent(ctx, HubService::class.java)) }
    }

    private fun hubServer(c: HubCore) = MiniHttp(
        cap = { _, p, h -> c.bodyCap(p, h) },
        workers = 4,
    ) { r ->
        // LAN subnet only (plus loopback); other private ranges (VPNs, carrier NAT) and Tailscale only when opted in.
        if (!HubNet.sameSubnet(r.source, PhoneSignInServer.lanAddress()) && !(hubOnTailscale && HubNet.tailscale(r.source)))
            return@MiniHttp MiniHttp.Resp.json(403, "{\"error\":\"not_allowed\"}")
        val resp = c.handle(r.method, r.path, r.headers, r.body, r.source)
        MiniHttp.Resp.json(resp.status, resp.json, resp.sig?.let { listOf("X-CE-Sig" to it) }.orEmpty())
    }

    /** The built-in hub listens on the LAN address only; on every interface (so Tailscale too) only when asked. */
    @Synchronized private fun restartServer() {
        val c = core ?: return
        server?.stop(); server = null
        val bind = if (hubOnTailscale) null else (PhoneSignInServer.lanAddress() ?: return)
        server = hubServer(c).takeIf { it.start(bind, listOf(PORT, PORT + 1, PORT + 2)) }
    }

    /** After this device handed the hub on, keep answering "moved" for two weeks so stragglers find the new hub. */
    private fun serveForwardingNote() {
        val f = hubStateFile().takeIf { it.isFile } ?: return
        val stateJson = f.readText()
        val st = Json.parseObj(stateJson) ?: return
        if (Json.s(st, "moved_to") == null || System.currentTimeMillis() - f.lastModified() > 14 * 86_400_000L) return
        val c = HubCore(Json.s(st, "hub_id") ?: return, deviceName, hubKey()).also { it.loadState(stateJson) }
        core = c
        val bind = PhoneSignInServer.lanAddress() ?: return
        server = hubServer(c).takeIf { it.start(bind, listOf(PORT, PORT + 1, PORT + 2)) }
    }

    /**
     * 1.37: the built-in hub is a real-session thing. In preview it would start a sticky foreground service (a
     * notification, wake and Wi-Fi locks) that can outlive the preview process, and put a key in the Android Keystore.
     */
    private fun hubAllowed(what: String): Boolean = me.proctor.shieldplayer.preview.NetGate.allowed(what)

    private fun stopSelfHub() {
        server?.stop(); server = null
        unregisterNsd()
        runCatching { ctx.stopService(Intent(ctx, HubService::class.java)) }
    }

    /** Stop syncing. Everything stays on this device. */
    @Synchronized fun leaveHub() {
        if (!hubAllowed("leave-hub")) return // preview never had a hub to leave (and must not stop a real one's service)
        if (mode == Mode.SELF || core?.movedTo != null) stopSelfHub()
        if (mode == Mode.SELF) runCatching { takeLoginsHome(loadCore()) } // never on a TV that only used a hub: those logins aren't its own
        mode = Mode.NONE; creds = null; hubUrl = null; hubId = null; hubName = null; needProve = false; hubDown.value = false; hubSaidNo = false
        sp.edit().remove("repair_needed").remove("pool_labels").remove("join_pending").remove("hub_tmdb").apply()
        pendingAsk = null; homeAsk.value = null
        refreshStatus()
    }

    /** The code on the hub TV's screen; "" while pairing is closed after too many wrong codes (then [reopenPairing]). */
    fun pairingCode(): String? = core?.takeIf { mode == Mode.SELF && it.movedTo == null }?.currentCode()

    /** 1.38 re-check R1: the hub TV's "New code" after a flood closed pairing: the built-in hub's `catseye_hub.py code`.
     *  Being at the hub TV is the built-in equivalent of the hub shell, so it may reset the wrong-guess budget. */
    fun reopenPairing() { core?.takeIf { mode == Mode.SELF && it.movedTo == null }?.newCode() }
    fun selfUrl(): String? = server?.let { s -> PhoneSignInServer.lanAddress()?.hostAddress?.let { "http://$it:${s.port}" } }
    fun pairedDevices(): List<String> = core?.deviceList()?.map { it.name }.orEmpty()

    /** "Move hub here": this device becomes the hub and takes everything from the old one (it needs `code --move`). */
    @Synchronized fun moveHubHere(oldUrl: String, code: String): String {
        if (!hubAllowed("move-hub")) return PREVIEW_NO_HUB
        val u = oldUrl.trim().trimEnd('/').let { if ("://" in it) it else "http://$it" }
        if (!HubNet.privateUrl(u)) return "Use the old hub's home-network address, like http://192.168.1.20:8765."
        becomeHub()
        val c = core ?: return "Couldn't start the hub here."
        val self = selfUrl() ?: return "This device has no home-network address right now."
        return try {
            SyncClient.moveHub(c, HttpTransport(u), code, self)
            syncNow()
            dataVersion.value++
            "Moved. This device is the hub now (${c.recordCount()} items)."
        } catch (e: HubUntrusted) { "The old hub didn't prove it knew the code."
        } catch (e: HubRefused) { "The old hub said no (${e.code ?: e.status}). Use a code from `catseye_hub.py code --move`."
        } catch (e: IOException) { "Can't reach the old hub." }
    }

    // ---------------------------------------------------------------- logins and keys

    /** This device's own logins (no hub). Encrypted with the Keystore vault. */
    fun localPool(): List<PoolLogin> = PoolLogin.list(vault.get("pool"))
    private fun saveLocalPool(l: List<PoolLogin>) = vault.put("pool", poolJson(l))
    private fun poolJson(l: List<PoolLogin>) = Json.obj("logins" to l.map { it.toMap() })
    /** 1.48: the logins this TV holds: its own, or the household's when it's the hub. Null on a TV that uses another hub, which never has them. */
    private fun loginsHere(): List<PoolLogin>? = when (mode) {
        Mode.NONE -> localPool()
        Mode.SELF -> union(loadCore().logins().filter { oursOrHousehold(it) }.mapNotNull { PoolLogin.from(it) }, localPool())
        Mode.CLIENT -> null
    }
    /** How many logins a backup made here can take along; null when another hub keeps them. */
    fun loginsToBackUp(): Int? = loginsHere()?.size

    /** What the setup page shows: labels and hosts only. With a hub, this TV never holds the passwords. */
    fun loginLabels(): List<LoginLabel> = when (mode) {
        Mode.NONE -> localPool().map { LoginLabel(it.id, it.label, runCatching { java.net.URI(it.server).host }.getOrNull()) }
        Mode.SELF -> core?.logins()?.mapNotNull { LoginLabel(Json.s(it, "id") ?: return@mapNotNull null, Json.s(it, "label") ?: "Login", runCatching { java.net.URI(Json.s(it, "server")).host }.getOrNull()) }.orEmpty()
        Mode.CLIENT -> (Json.parseObj(sp.getString("pool_labels", null))?.get("logins") as? List<*>)?.filterIsInstance<Map<*, *>>()
            ?.mapNotNull { LoginLabel(Json.s(it, "id") ?: return@mapNotNull null, Json.s(it, "label") ?: "Login", Json.s(it, "host")) }.orEmpty()
    }

    fun poolSize() = loginLabels().size

    /** Adds one login: to the hub's pool when there is a hub, else to this device's own. */
    fun addLogin(l: PoolLogin): Boolean {
        if (mode == Mode.NONE) { saveLocalPool(localPool().filter { it.id != l.id } + l); return true }
        val c = client() ?: return false
        return runCatching { c.addLogin(l); pullFromHub(c) }.isSuccess
    }

    fun removeLogin(id: String): Boolean {
        if (mode == Mode.NONE) { saveLocalPool(localPool().filter { it.id != id }); return true }
        val c = client() ?: return false
        return runCatching { c.removeLogin(id); pullFromHub(c) }.isSuccess
    }

    /** Checks one login with its provider. With a hub the check borrows it with a short lease. Never echoes anything. */
    fun testLogin(id: String): String {
        val login: PoolLogin; var leased: String? = null
        val c = client()
        if (mode == Mode.NONE || c == null) login = localPool().firstOrNull { it.id == id } ?: return "No such login."
        else when (val r = runCatching { c.lease("test", loginId = id) }.getOrNull()) {
            is SyncClient.LeaseResult.Got -> { login = r.login; leased = r.leaseId; ledger.add(r.leaseId); rememberHubLogin(login.server, login.username, login.id) }
            is SyncClient.LeaseResult.Busy -> return "That login is streaming right now, so it works."
            else -> return HubWords.DOWN + ", so it couldn't be checked."
        }
        try {
            if (DemoMode.isDemo(login.server)) return "Works (demo)."
            val chk = runCatching { XtreamClient(login.creds()).accountCheck() }.getOrNull() ?: return "Couldn't reach that provider."
            return if (!chk.authOk) "The provider refused that login." else "Works: ${chk.activeConnections} of ${chk.maxConnections} streams in use."
        } finally { leased?.let { l -> c?.release(l); ledger.remove(l) } }
    }

    /** OpenSubtitles details from the setup page: kept here; on the in-app hub they're also the household's. */
    fun setOpenSubtitles(os: Map<String, String>) {
        if (mode == Mode.SELF) core?.let { h -> h.writeSecrets(h.mergeSecrets(mapOf("opensubtitles" to os), h.readSecrets())) }
    }

    /** 1.48: the TMDB key here is the hub's: it comes back within minutes, so this TV can't remove or change it. */
    val tmdbFromHub: Boolean get() = mode != Mode.NONE && sp.getBoolean("hub_tmdb", false)

    @Volatile private var pulledAt = 0L
    private fun pullFromHub(c: SyncClient) {
        runCatching {
            val labels = Json.obj("logins" to c.logins().map { mapOf("id" to it.id, "label" to it.label, "host" to it.host) })
            if (labels != sp.getString("pool_labels", null)) sp.edit().putString("pool_labels", labels).apply()
            pulledAt = System.currentTimeMillis()
            val s = c.keys()
            // A TMDB key set from the CLI reaches every TV.
            val tmdb = (s["tmdb"] as? Map<*, *>)?.let { Json.s(it, "key") }?.takeIf { it.isNotBlank() && me.proctor.shieldplayer.Tmdb.validKeyShape(it) }
            tmdb?.let { me.proctor.shieldplayer.Tmdb.setKey(ctx, it) }
            if (sp.getBoolean("hub_tmdb", false) != (tmdb != null)) sp.edit().putBoolean("hub_tmdb", tmdb != null).apply()
            (s["opensubtitles"] as? Map<*, *>)?.let { os ->
                val st = me.proctor.shieldplayer.subs.SubtitleSettings(ctx)
                Json.s(os, "key")?.takeIf { it.isNotBlank() && it.length <= 80 && st.apiKey.isBlank() }?.let { st.apiKey = it }
                Json.s(os, "username")?.takeIf { it.isNotBlank() && it.length <= 80 && st.username.isBlank() }?.let { st.username = it }
                Json.s(os, "password")?.takeIf { it.isNotEmpty() && it.length <= 200 && st.password.isEmpty() }?.let { st.password = it }
            }
        }
    }

    // ---------------------------------------------------------------- leases

    sealed interface Access {
        /** [note] (1.50): one line to show as it starts ([AwayWords.NOTE]). */
        data class Ok(val creds: Credentials, val leaseId: String?, val label: String?, val note: String? = null) : Access
        /** [message], [body] and [retry]: the player's card. [AwayWords.ANYWAY] on it needs [playAnyway] first. */
        data class Busy(val message: String, val body: String = "Stop the other stream, or wait a moment and try again.", val retry: String = "Try again") : Access
    }

    /** Lease id the player holds -> the job keeping it alive. A lost lease is re-taken quietly when possible. */
    private val heartbeats = java.util.concurrent.ConcurrentHashMap<String, Job>()
    /** 1.35: lease handle -> (login id, login key), so a second tile never asks for tile A's login. */
    private val leaseLogins = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    /** 1.35: lease handle -> its tile role ("live" or "multiview"), sent on each heartbeat. Unset: no role sent. */
    private val roles = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** 1.35 (second opinion 7): every hub lease id this TV holds, on flash, so the next start can release them. */
    private val ledger = LeaseLedger(LeaseLedger.Prefs(ctx.getSharedPreferences("leases", Context.MODE_PRIVATE)))
    private val current = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Lease handle -> the StreamGate slot playing on it, so a revoke closes the stream before the hub hears back. */
    private val slots = java.util.concurrent.ConcurrentHashMap<String, me.proctor.shieldplayer.StreamSlot>()

    // 1.50, playing without the hub (AwayPlay.kt).
    /** Counts the hub's answers, so a stream that plays without a lease hears that the hub is back. */
    private val hubAnswers = java.util.concurrent.atomic.AtomicLong()
    /** When a play last found no hub, after every retry; 0 once the hub has answered. */
    @Volatile private var hubLostAt = 0L
    @Volatile private var awaySaid = false
    private val awayYes = AnywayYes()
    /** 1.50: a play waits for this TV's own last stream to leave the service's count ([AwayWords.CHECKING]). */
    val awayChecking = MutableStateFlow(false)
    /** The last "not now" (login key, when, what), so pressing through channels under the card doesn't ask at every press. */
    @Volatile private var awayNo: Triple<String, Long, Access.Busy>? = null
    /** Lease handle -> login key: this TV's streams that play without the hub. Changed with [awayLock], as is taking a lease for one. */
    private val awayStreams = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val awayLock = Any()
    /** Login key -> when this TV's own last stream on it ended. */
    private val lastOurs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** The hub's last word to this TV was that it isn't paired (or was removed). Kept across restarts: no hub to ask doesn't turn it into a yes. */
    private var hubSaidNo: Boolean get() = sp.getBoolean("hub_said_no", false); set(v) { sp.edit().putBoolean("hub_said_no", v).apply() }
    @Volatile @androidx.annotation.VisibleForTesting internal var awayTimes = AwayRules.Times()
    /** The TV service's own count for a login (tests answer for the service here). */
    @Volatile @androidx.annotation.VisibleForTesting internal var accountCheckFor: (Credentials) -> AccountCheck? =
        { c -> runCatching { XtreamClient(c, connectMs = 6_000, readMs = 10_000).accountCheck() }.getOrNull() }

    /** "Play anyway" ([AwayWords.NO_COUNT]): holds until the hub answers again, or [AnywayYes] ends it. */
    fun playAnyway() { awayYes.say(System.currentTimeMillis()); awayNo = null }

    /** 1.17: the hub gave this TV's login to a priority TV. The stream is already stopped when this arrives. */
    data class Revoked(val handle: String, val by: String)
    val leaseRevoked = MutableSharedFlow<Revoked>(extraBufferCapacity = 8)

    /** The player tells which slot plays on [leaseId], so a revoke can stop it through StreamGate at once. */
    fun bindSlot(leaseId: String?, slot: me.proctor.shieldplayer.StreamSlot?) {
        if (leaseId == null) return
        if (slot == null) slots.remove(leaseId) else slots[leaseId] = slot
    }

    /**
     * A login for one stream. With a hub: lease a free login (renewed every beat), skipping any the provider says
     * is busy outside Cats Eye. Without a hub: this device's own login (or its preferred local login on the same
     * provider). 1.50: with a hub that can't be reached, [playAway]. Cancellation-safe: if the caller goes away while this runs, a lease it got
     * is released, not leaked.
     */
    suspend fun acquire(own: Credentials, purpose: String): Access {
        var got: String? = null
        try {
            return withContext(Dispatchers.IO) { val ctx = coroutineContext; acquireBlocking(own, purpose, { ctx.isActive }) { got = it } }
        } catch (e: CancellationException) {
            got?.let { release(it) }
            throw e
        }
    }

    private fun acquireBlocking(own: Credentials, purpose: String, alive: () -> Boolean = { true }, onLease: (String) -> Unit): Access {
        // No pairing to ask with: a login from the hub doesn't play (H2, 1.17).
        var c = client() ?: return if (mode == Mode.NONE) Access.Ok(localPreferred(own), null, null) else HubLogins.whenRefused(own, hubLoginKeys(), AwayWords.NOT_PAIRED, localPreferred(own))
        // 1.50: no hub a moment ago, and it hasn't been back: not searched for again before every channel and episode.
        if (hubLostAt != 0L && (hubDown.value || System.currentTimeMillis() - hubLostAt < awayTimes.hubLostMs) && HubLogins.key(own) in hubLoginKeys())
        {
            awayNo?.let { (k, at, no) -> if (k == HubLogins.key(own) && System.currentTimeMillis() - at in 0 until awayTimes.noStandsMs) return no }
            playAway(own, purpose, alive, onLease, settle = false).let { if (it is Access.Ok || !alive()) return it }
        }
        ledger.drainOnce { c.release(it) } // 1.35: a crashed run's leases are released before this TV asks again
        val exclude = ArrayList<String>()
        val host = LeasePolicy.hostOf(own.server)
        repeat(4) {
            // N6 (1.18): the lease's clock starts when the request that granted it was SENT, never when its answer
            // arrived (a slow answer would otherwise push this TV's stop past the hub's deadline).
            val sentAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
            // 1.39 (living room): the hub's address went quiet: find the hub again (mDNS, proved with this TV's key)
            // and ask once more there before saying it can't be reached.
            // 1.39.1 F2, F6: only an I/O error or timeout (never a refusal: the hub answered) starts this, and when no
            // other hub is found the saved address is proved again and asked once more (a slow but healthy hub).
            // 1.39.1 N2: one ask id for this ask and its retry, so a lease granted after this TV stopped waiting comes
            // back to it instead of a second login, "busy" with itself, or its device limit (a 1.39.1 hub; older ones
            // ignore it).
            val ask = newAskId()
            var r = try { c.lease(purpose, exclude, host = host, askId = ask) } catch (e: Exception) {
                val retry = (e is HubMoved && followMove(e.url)) || (e is IOException && reachHub())
                if (!retry) return noLease(e, own, purpose, alive, onLease)
                c = client() ?: return HubLogins.whenRefused(own, hubLoginKeys(), AwayWords.NOT_PAIRED)
                try { c.lease(purpose, exclude, host = host, askId = ask) } catch (e2: Exception) { return noLease(e2, own, purpose, alive, onLease) }
            }
            hubAnswered() // review 1.22 B-S1: the hub answered a lease, so it isn't down
            if (r is SyncClient.LeaseResult.Pending) {
                // A priority TV: the login is reserved; wait for the old holder to stop (the hub decides when it's safe).
                onLease(r.leaseId); ledger.add(r.leaseId)
                r = waitForHandover(c, r, alive, sentAt) ?: return Access.Busy(LeasePolicy.busyMessage(emptyList()))
            }
            when (r) {
                is SyncClient.LeaseResult.NoLogins -> return Access.Ok(own, null, null)
                is SyncClient.LeaseResult.DeviceLimit -> { me.proctor.shieldplayer.ErrorLog.add("lease", "device_limit"); return Access.Busy(Multiview.DEVICE_LIMIT_MESSAGE) }
                is SyncClient.LeaseResult.Busy -> return Access.Busy(LeasePolicy.busyMessage(r.holders))
                is SyncClient.LeaseResult.Pending -> return Access.Busy(LeasePolicy.busyMessage(emptyList()))
                is SyncClient.LeaseResult.Got -> {
                    onLease(r.leaseId); ledger.add(r.leaseId)
                    val login = r.login
                    rememberHubLogin(login.server, login.username, login.id)
                    val first = if (DemoMode.isDemo(login.server)) null else runCatching { XtreamClient(login.creds()).accountCheck() }.getOrNull()
                    val check = if (r.settleMs > 0) LeasePolicy.settle(r.settleMs, first, { runCatching { XtreamClient(login.creds()).accountCheck() }.getOrNull() }, { Thread.sleep(it) }) else first
                    if (LeasePolicy.busyOutside(check)) { c.release(r.leaseId); ledger.remove(r.leaseId); exclude += login.id; return@repeat }
                    current[r.leaseId] = r.leaseId
                    leaseLogins[r.leaseId] = login.id to HubLogins.key(login.server, login.username)
                    keepAlive(c, r.leaseId, r.leaseId, login.id, purpose, r.ttlMs, r.beatMs, sentAt.get(), login.creds())
                    val creds = if (DemoMode.isDemo(login.server)) DemoMode.credentials(login.server, login.username) else login.creds()
                    return Access.Ok(creds, r.leaseId, login.label)
                }
            }
        }
        return Access.Busy(LeasePolicy.busyMessage(emptyList()))
    }

    /** 1.50: the hub gave no lease. It said no: that stands. It couldn't be reached, after every retry: [playAway]. */
    private fun noLease(e: Exception, own: Credentials, purpose: String, alive: () -> Boolean, onLease: (String) -> Unit): Access = when {
        e is IOException || e is HubMoved -> { hubLostAt = System.currentTimeMillis(); playAway(own, purpose, alive, onLease) }
        hubSaidNo -> HubLogins.whenRefused(own, hubLoginKeys(), AwayWords.NOT_PAIRED)
        else -> HubLogins.whenRefused(own, hubLoginKeys(), AwayWords.HUB_TROUBLE)
    }

    /**
     * 1.50: no hub to ask, so the TV service is asked whether the login saved on this TV is free. Free: it plays, under a
     * handle of its own ([watchAway] takes a real lease for it when the hub is back). In use, or no answer: it doesn't.
     * A login typed on this TV that was never the hub's plays unasked, as it always has. [settle]: worth waiting for this
     * TV's own last stream to leave the count.
     */
    private fun playAway(own: Credentials, purpose: String, alive: () -> Boolean, onLease: (String) -> Unit, settle: Boolean = true): Access {
        val key = HubLogins.key(own)
        if (key !in hubLoginKeys()) return Access.Ok(own, null, null)
        if (hubSaidNo) return AwayWords.NOT_PAIRED
        val t = awayTimes
        val start = System.currentTimeMillis()
        val seen = hubAnswers.get()
        val onNow = awayStreams.containsValue(key) || leaseLogins.values.any { it.second == key }
        val sinceOurs = lastOurs[key]?.let { start - it }?.takeIf { it >= 0 && !onNow }
        if (!DemoMode.isDemo(own.server) && (sinceOurs == null || sinceOurs >= t.graceMs)) {
            var says = AwayRules.read(accountCheckFor(own))
            // Its own last stream may be all that's counted: not "somewhere else" until it can't be. The guide's small preview just doesn't play.
            val until = if (settle && purpose != "guide-preview" && sinceOurs != null && sinceOurs < t.oursMs) start - sinceOurs + t.oursMs else start
            if (says == AwayRules.Says.IN_USE && start < until) try {
                awayChecking.value = true
                fun on() = alive() && hubAnswers.get() == seen
                while (says == AwayRules.Says.IN_USE && System.currentTimeMillis() < until && on()) {
                    val next = System.currentTimeMillis() + t.settleStepMs
                    while (System.currentTimeMillis() < next && on()) Thread.sleep(50)
                    if (on()) says = AwayRules.read(accountCheckFor(own))
                }
            } finally { awayChecking.value = false }
            // The hub is back: it's the one to ask.
            if (says == AwayRules.Says.IN_USE && settle && hubAnswers.get() != seen && alive()) return acquireBlocking(own, purpose, alive, onLease)
            AwayWords.no(says)?.takeUnless { says == AwayRules.Says.NO_COUNT && awayYes.stands(System.currentTimeMillis(), awayStreams.isNotEmpty()) }?.let { no ->
                // One that may be this TV's own last stream isn't kept: the next press may find it gone.
                val at = System.currentTimeMillis()
                val maybeOurs = says == AwayRules.Says.IN_USE && lastOurs[key]?.let { at - it in 0 until t.oursMs } == true
                awayNo = if (maybeOurs) null else Triple(key, at, no)
                return no
            }
        }
        val handle = AWAY + newAskId()
        onLease(handle)
        watchAway(handle, own, purpose, leaseMs = null)
        // Said once; the guide's small preview has nowhere to say it.
        val note = if (awaySaid || purpose == "guide-preview") null else AwayWords.NOTE.also { awaySaid = true }
        return Access.Ok(own, handle, null, note)
    }

    /**
     * 1.50: a stream that plays without the hub. Once the hub answers, it gets a lease on the login that's playing and
     * carries on under it, with the picture untouched. Until then, the service's count is looked at again (another
     * TV may have started in the same second, and a stream that lost its lease can't hear that the hub gave the login
     * away): [Looks] says when, and whether this TV is the one that stops.
     * [leaseMs]: how long a lease lasts, for a stream that had one; null for one that started without the hub.
     */
    private fun watchAway(handle: String, play: Credentials, purpose: String, leaseMs: Long?) = synchronized(awayLock) {
        val key = HubLogins.key(play)
        val t = awayTimes
        awayStreams[handle] = key
        heartbeats[handle] = scope.launch {
            var seen = hubAnswers.get()
            var askHub = leaseMs != null && reachHub() // the hub may only have moved, or been slow
            if (leaseMs != null && !askHub) hubLostAt = System.currentTimeMillis()
            var hubAt = 0L
            val looks = Looks(t, deviceId, leased = leaseMs != null, now = System.currentTimeMillis())
            fun closed() = maxOf(lastOurs[key] ?: 0L, slots[handle]?.closedAt ?: 0L)
            while (mode == Mode.CLIENT) {
                val now = System.currentTimeMillis()
                // Every sync is an answer too: one it's already asking keeps its own pace.
                if (hubAnswers.get() != seen) { seen = hubAnswers.get(); if (!askHub) { askHub = true; hubAt = 0 } }
                if (askHub && now >= hubAt) when (rejoin(handle, play, key, purpose, leaseMs)) {
                    Rejoin.DONE -> return@launch
                    Rejoin.REFUSED -> { lost(handle); return@launch }
                    Rejoin.NOT_REACHED -> askHub = false
                    Rejoin.HELD -> { looks.heldByAnother(now); hubAt = now + looks.heldWaitMs() }
                    Rejoin.LATER -> hubAt = now + t.hubRetryMs
                }
                if (!DemoMode.isDemo(play.server) && looks.due(now, closed())) {
                    val c = accountCheckFor(play)
                    if (looks.answer(now, closed(), c)) { lost(handle, ours = false); return@launch }
                }
                delay(t.tickMs)
            }
        }
    }

    private enum class Rejoin { DONE, /** The hub says this TV isn't its own any more. */ REFUSED, NOT_REACHED, /** Answered: another TV has this login. */ HELD, /** Answered, but no lease yet. */ LATER }

    /** 1.50: a lease for the login that's already playing here. Asked for by its id, so the hub never bumps another TV for it. */
    private fun rejoin(handle: String, play: Credentials, key: String, purpose: String, leaseMs: Long?): Rejoin {
        val c = client() ?: return Rejoin.REFUSED
        val role = roles[handle] ?: purpose
        try {
            // The lease it had comes first: still good, or a priority TV was given it meanwhile, and then this one stops.
            val had = if (leaseMs != null) current[handle] else null
            if (had != null) {
                val sent = System.currentTimeMillis()
                when (val b = c.beat(had, roles[handle])) {
                    is SyncClient.Beat.Revoked -> { revoked(c, handle, had, b.by); return Rejoin.DONE }
                    is SyncClient.Beat.Renewed -> {
                        synchronized(awayLock) { if (awayStreams.remove(handle) != null) leaseLogins[handle]?.let { keepAlive(c, handle, had, it.first, purpose, leaseMs!!, b.beatMs, sent, play) } }
                        hubAnswered()
                        return Rejoin.DONE
                    }
                    SyncClient.Beat.Gone -> {}
                }
            }
            val id = loginIds()[key] ?: findLoginId(c, key, LeasePolicy.hostOf(play.server)) ?: return Rejoin.LATER
            val sentAt = System.currentTimeMillis()
            val r = c.lease(role, loginId = id, askId = newAskId())
            if (r !is SyncClient.LeaseResult.Got) {
                // A hub says "busy" for an id it doesn't have as well: forgotten only when it's not on its list any more.
                val known = r != SyncClient.LeaseResult.NoLogins && c.logins().any { it.id == id }
                if (!known) rememberLoginId(key, null)
                return if (known && r is SyncClient.LeaseResult.Busy) Rejoin.HELD else Rejoin.LATER
            }
            if (HubLogins.key(r.login.server, r.login.username) != key) { c.release(r.leaseId); rememberLoginId(key, null); return Rejoin.LATER }
            ledger.add(r.leaseId)
            // Only decided in the lock: [release] takes it on the main thread, so nothing in it goes to the network or the disk.
            var was: String? = null
            val kept = synchronized(awayLock) {
                (awayStreams.remove(handle) != null).also { on ->
                    if (on) {
                        was = current.put(handle, r.leaseId)
                        leaseLogins[handle] = id to key
                        keepAlive(c, handle, r.leaseId, id, purpose, r.ttlMs, r.beatMs, sentAt, play)
                    }
                }
            }
            if (kept) was?.let { ledger.remove(it) } else { c.release(r.leaseId); ledger.remove(r.leaseId) } // else: the stream ended meanwhile
            hubAnswered()
            return Rejoin.DONE
        } catch (e: IOException) { return if (hubSaidNo) Rejoin.REFUSED else Rejoin.NOT_REACHED // a heartbeat's "not paired" comes as one of these
        } catch (e: HubMoved) { return Rejoin.NOT_REACHED // the sync follows it and answers from there
        } catch (e: HubRefused) { return if (hubSaidNo) Rejoin.REFUSED else Rejoin.LATER }
    }

    /** The hub's id for the login with [key], when this TV never leased it since 1.50: borrowed and given straight back, as [testLogin] does. */
    private fun findLoginId(c: SyncClient, key: String, host: String?): String? {
        val not = ArrayList<String>()
        repeat(4) {
            val g = c.lease("test", not, host = host) as? SyncClient.LeaseResult.Got ?: return null
            c.release(g.leaseId)
            rememberHubLogin(g.login.server, g.login.username, g.login.id)
            if (HubLogins.key(g.login.server, g.login.username) == key) return g.login.id
            not += g.login.id
        }
        return null
    }

    /**
     * 1.17: a TV that just joined the hub with no login of its own signs in with one from the household pool. The
     * lease is only for reading the login and is given straight back: playback leases its own as it always has.
     */
    fun leaseForSignIn(): HubSignIn.Result {
        val ask = newAskId()
        fun once(c: SyncClient) = HubSignIn.signIn(c, ask) { login ->
            rememberHubLogin(login.server, login.username, login.id)
            (if (DemoMode.isDemo(login.server)) DemoMode.credentials(login.server, login.username) else login.creds())
                .also { rememberHubLogin(it.server, it.username) } // the saved login is what later streams ask with
        }
        val r = once(client() ?: return HubSignIn.Result.Unreachable)
        // 1.39 (living room): a quiet address gets one search for the hub (or one more proof of the saved one) and one
        // more try. 1.39.1 F6: a refusal is the hub answering, so it's never searched for. N1: our retired hub's
        // signed forwarding note is followed (the new address must still prove itself) and asked once there.
        return when {
            r is HubSignIn.Result.Moved -> if (followMove(r.url)) once(client() ?: return HubSignIn.Result.Unreachable) else HubSignIn.Result.Unreachable
            r == HubSignIn.Result.Unreachable && reachHub() -> once(client() ?: return r)
            else -> r
        }
    }

    /**
     * Claims a pending lease every retry until the hub hands it over. The hub hands over only when the old holder has
     * released (a 1.17 TV: about 2 to 4 s) or its lease deadline has passed (a 1.16 or unreachable TV: up to the
     * lease TTL plus a 5 s margin, about 50 s), so the give-up is the TTL plus 15 s (60 s), and stops early when
     * the caller has gone (Back, off screen).
     */
    private fun waitForHandover(c: SyncClient, p: SyncClient.LeaseResult.Pending, alive: () -> Boolean,
                                sentAt: java.util.concurrent.atomic.AtomicLong = java.util.concurrent.atomic.AtomicLong()): SyncClient.LeaseResult? {
        val until = System.currentTimeMillis() + LeasePolicy.handoverGiveUpMs(p.ttlMs)
        while (System.currentTimeMillis() < until && alive()) {
            Thread.sleep(p.retryMs)
            sentAt.set(System.currentTimeMillis()) // N6: the claim that hands the lease over starts its clock
            val r = try { c.claim(p.leaseId) } catch (e: IOException) { null }
            if (r != null) { if (r !is SyncClient.LeaseResult.Got) ledger.remove(p.leaseId); return r }
        }
        c.release(p.leaseId); ledger.remove(p.leaseId)
        return null
    }

    /** Renews every beat (2 s from a 1.17 Pi hub while playing). Network trouble is retried until the lease's own
     *  deadline; a refusal tries to re-take the same login once; a revoke stops the stream and never re-takes it.
     *  1.50: no answer at all by the deadline: the stream carries on without the hub ([watchAway]), on [play], the login it's on. */
    private fun keepAlive(c: SyncClient, handle: String, leaseId: String, loginId: String, purpose: String, ttl: Long, beat: Long, grantedSentAt: Long, play: Credentials) {
        heartbeats[handle] = scope.launch {
            var id = leaseId
            val deadline = java.util.concurrent.atomic.AtomicLong(LeaseClock.deadline(grantedSentAt, ttl))
            val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
            fun stop() { if (stopped.compareAndSet(false, true)) lost(handle) }
            fun noAnswer() { if (stopped.compareAndSet(false, true) && !carryOn(handle, play, purpose, ttl)) lost(handle) }
            // Final check 1.17 H4: stop (1.50: or carry on without it) 5 s before the lease deadline on a timer, even while a heartbeat call hangs, so
            // a priority TV that the hub lets start at this lease's deadline never overlaps this stream.
            val timer = launch {
                while (true) {
                    val left = deadline.get() - 5_000 - System.currentTimeMillis()
                    if (left <= 0) { noAnswer(); return@launch }
                    delay(left)
                }
            }
            try {
                var wait = beat
                while (!stopped.get()) {
                    delay(wait)
                    val sent = System.currentTimeMillis() // N6: taken before the call, so a slow answer can't stretch the lease
                    val renewed = try { c.beat(id, roles[handle]) } catch (e: IOException) { null }
                    if (stopped.get()) return@launch // the deadline timer already stopped the stream
                    when (renewed) {
                        is SyncClient.Beat.Renewed -> { deadline.set(LeaseClock.deadline(sent, ttl)); wait = renewed.beatMs }
                        null -> if (System.currentTimeMillis() > deadline.get() - 5_000) { noAnswer(); return@launch } else wait = minOf(beat, 5_000L)
                        is SyncClient.Beat.Revoked -> { stopped.set(true); revoked(c, handle, id, renewed.by); return@launch }
                        SyncClient.Beat.Gone -> {
                            val sentAgain = System.currentTimeMillis()
                            val again = runCatching { c.lease(roles[handle] ?: purpose, loginId = loginId) }.getOrNull() as? SyncClient.LeaseResult.Got
                            if (again == null) { stop(); return@launch }
                            ledger.replace(id, again.leaseId)
                            id = again.leaseId; current[handle] = id; deadline.set(LeaseClock.deadline(sentAgain, again.ttlMs)); wait = again.beatMs
                        }
                    }
                }
            } finally { timer.cancel() }
        }
    }

    /** 1.50: the hub went quiet under a stream that's playing. False: it said no before that, or there's no stream any more. */
    private fun carryOn(handle: String, play: Credentials, purpose: String, ttl: Long): Boolean = synchronized(awayLock) {
        if (mode != Mode.CLIENT || hubSaidNo || !current.containsKey(handle)) return false
        watchAway(handle, play, purpose, leaseMs = ttl)
        true
    }

    private fun revoked(c: SyncClient, handle: String, id: String, by: String) {
        heartbeats.remove(handle); current.remove(handle); roles.remove(handle)
        synchronized(awayLock) { awayStreams.remove(handle) }
        leaseLogins.remove(handle)?.let { lastOurs.remove(it.second) } // the next stream on it is the other TV's
        leaseRevoked.tryEmit(Revoked(handle, by)) // the screen stops its player and shows where the stream went
        Revocation.stopThenRelease(slots.remove(handle)) { c.release(id); ledger.remove(id) }
    }

    /** The lease couldn't be kept: the stream stops through StreamGate at once (not only when the screen hears). */
    private fun lost(handle: String, ours: Boolean = true) {
        ended(handle, ours)
        heartbeats.remove(handle); val id = current.remove(handle) ?: handle; roles.remove(handle)
        ledger.remove(id) // the hub dropped it, or drops it within 5 s (the deadline timer): nothing to release at the next start
        slots.remove(handle)?.release(); leaseLost.tryEmit(handle)
    }

    /** 1.50: this TV's stream on [handle] is over. [ours] false: somebody else is on that login, so the count isn't this TV's own. */
    private fun ended(handle: String, ours: Boolean = true) {
        val away = synchronized(awayLock) { awayStreams.remove(handle) }
        if (away != null) awayYes.streamed(System.currentTimeMillis())
        val key = leaseLogins.remove(handle)?.second ?: away ?: return
        if (ours) lastOurs[key] = System.currentTimeMillis() else lastOurs.remove(key)
    }

    fun release(leaseId: String?) {
        leaseId ?: return
        val id = synchronized(awayLock) {
            ended(leaseId)
            heartbeats.remove(leaseId)?.cancel()
            slots.remove(leaseId); roles.remove(leaseId)
            current.remove(leaseId) ?: leaseId
        }
        if (id.startsWith(AWAY)) return // never was the hub's
        scope.launch { client()?.release(id); ledger.remove(id); if (id != leaseId) ledger.remove(leaseId) }
    }

    /** 1.35: releases the lease ids a crashed or force-stopped run left on flash (once per process). */
    private fun drainLeases() { if (mode == Mode.CLIENT) client()?.let { c -> ledger.drainOnce { c.release(it) } } }

    /** 1.35 (second opinion 5): a tile's role, sent on its heartbeat ("multiview" for a second tile, "live" for one game). */
    fun setTileRole(leaseId: String?, role: String) { if (leaseId != null) roles[leaseId] = role }

    /**
     * 1.35 multiview: the second game's login. Only a real hub lease (never this TV's own or saved logins), never tile
     * A's login, and only after [probe] says a second hardware decoder starts here. [tileA] is tile A's lease handle.
     * [onWait] hears the hub's countdown while a priority TV waits on a handover. Cancellation-safe: Back or ON_STOP
     * cancelling the caller releases whatever it held. Tile B never retries on its own.
     */
    suspend fun acquireMultiview(own: Credentials, tileA: String?, probe: () -> Boolean, onWait: (Int) -> Unit = {}): Multiview.Result {
        val got = java.util.concurrent.atomic.AtomicReference<String?>(null)
        try {
            val r = withContext(Dispatchers.IO) {
                val cc = coroutineContext
                // 1.50: no hub under the first game, so there's no second login for another (and no search for the hub each time).
                if (tileA != null && awayStreams.containsKey(tileA)) return@withContext Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN)
                val c = if (mode == Mode.CLIENT) client() else null
                c?.let { cl -> ledger.drainOnce { cl.release(it) } }
                val info = tileA?.let { leaseLogins[it] }
                Multiview.acquire(
                    clientMode = mode == Mode.CLIENT, api = c?.let { Multiview.ClientApi(it) },
                    tileA = Multiview.TileA(tileA, info?.first, info?.second), host = LeasePolicy.hostOf(own.server), self = deviceName,
                    probe = probe,
                    check = { login -> if (DemoMode.isDemo(login.server)) null else runCatching { XtreamClient(login.creds()).accountCheck() }.getOrNull() },
                    alive = { cc.isActive }, onWait = onWait,
                    onLease = { id -> got.set(id); ledger.add(id) }, onReleased = { id -> got.compareAndSet(id, null); ledger.remove(id) },
                )
            }
            if (r is Multiview.Result.Ok) {
                val c = client() ?: run { release(r.leaseId); return Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN) }
                rememberHubLogin(r.creds.server, r.creds.username, r.loginId)
                current[r.leaseId] = r.leaseId
                leaseLogins[r.leaseId] = r.loginId to r.loginKey
                roles[r.leaseId] = Multiview.PURPOSE
                keepAlive(c, r.leaseId, r.leaseId, r.loginId, Multiview.PURPOSE, r.ttlMs, r.beatMs, r.sentAt, r.creds)
                val creds = if (DemoMode.isDemo(r.creds.server)) DemoMode.credentials(r.creds.server, r.creds.username) else r.creds
                return r.copy(creds = creds)
            }
            return r
        } catch (e: CancellationException) {
            got.get()?.let { release(it) }
            throw e
        } catch (e: Exception) {
            // Review S2: nothing on this path may crash the app; whatever it held goes back.
            me.proctor.shieldplayer.ErrorLog.add("multiview", e.javaClass.simpleName)
            got.get()?.let { release(it) }
            return Multiview.Result.Refused(Multiview.Refusal.HUB_DOWN)
        }
    }

    // ---------------------------------------------------------------- streams on this TV (1.17)

    /** Once after joining a hub, when no TV in the house is priority yet. Null otherwise (and after it's shown). */
    fun mainTvTip(): String? {
        if (!sp.getBoolean("main_tip_due", false) || mode != Mode.CLIENT) return null
        val v = streams() ?: return null
        sp.edit().putBoolean("main_tip_due", false).apply()
        return if (v.priorityTvExists) null else MAIN_TV_TIP
    }

    /** No hub: this TV's preferred local login, used when it's on the same provider as the catalog. */
    var localHome: String?
        get() = sp.getString("local_home", null)
        set(v) { sp.edit().putString("local_home", v).apply() }

    /** H2: hashes of logins that came from (or went to) the hub; see [HubLogins]. */
    private fun hubLoginKeys(): Set<String> = sp.getStringSet("hub_login_keys", null).orEmpty()
    /** 1.50: login key -> the hub's id for it, so a stream that played without the hub can ask for a lease on that very login. */
    private fun loginIds(): Map<String, String> = Json.parseObj(sp.getString("hub_login_ids", null))?.entries
        ?.mapNotNull { (a, b) -> if (a is String && b is String) a to b else null }?.toMap().orEmpty()
    private fun rememberLoginId(key: String, id: String?) = synchronized(this) {
        val have = loginIds()
        if (have[key] != id) sp.edit().putString("hub_login_ids", Json.obj((if (id == null) have - key else have + (key to id)).map { it.key to it.value })).apply()
    }
    private fun rememberHubLogin(server: String, username: String, id: String? = null) {
        val k = HubLogins.key(server, username)
        if (id != null) rememberLoginId(k, id)
        synchronized(this) { val have = hubLoginKeys(); if (k !in have) sp.edit().putStringSet("hub_login_keys", HashSet(have) + k).apply() }
    }

    private fun localPreferred(own: Credentials): Credentials {
        val pref = localHome ?: return own
        val l = localPool().firstOrNull { it.id == pref } ?: return own
        return if (LeasePolicy.hostOf(l.server) == LeasePolicy.hostOf(own.server)) l.creds() else own
    }

    /** Why [streams] came back null the last time (living room 1.17 #7: it used to say "not reachable" for all). */
    enum class StreamsProblem { NONE, SELF_HUB, NOT_PAIRED, NO_PRIORITY, REFUSED, UNREACHABLE }
    @Volatile var streamsProblem = StreamsProblem.NONE; private set

    /** What Settings > Streams on this TV shows (labels and hosts only). Null: see [streamsProblem]. */
    fun streams(): SyncClient.Streams? {
        streamsProblem = StreamsProblem.NONE
        if (mode == Mode.NONE) return SyncClient.Streams(localHome?.takeIf { id -> localPool().any { it.id == id } }, false, false, false, false, loginLabels(), emptyList())
        if (mode != Mode.CLIENT) { streamsProblem = StreamsProblem.SELF_HUB; return null }
        val c = client() ?: run { streamsProblem = StreamsProblem.NOT_PAIRED; return null }
        return try { c.streams().also { if (it == null) streamsProblem = StreamsProblem.NO_PRIORITY } }
        catch (e: HubRefused) { streamsProblem = StreamsProblem.REFUSED; null }
        catch (e: Exception) { streamsProblem = StreamsProblem.UNREACHABLE; null }
    }

    /** The line Settings shows when there's no streams view; it agrees with the sync line above it. */
    object StreamsText {
        fun of(problem: StreamsProblem, syncOk: Boolean): String = when (problem) {
            StreamsProblem.SELF_HUB -> "Stream priority needs a Pi hub. This TV's built-in hub gives the first free login."
            StreamsProblem.NOT_PAIRED -> "This TV isn't paired with a hub yet."
            StreamsProblem.NO_PRIORITY -> "This hub doesn't do stream priority yet. Update the hub to choose a login for each TV."
            StreamsProblem.REFUSED -> if (syncOk) "The hub answered but wouldn't share stream priority. Update the hub, or pair this TV again." else "The hub refused this TV. Pair it again."
            StreamsProblem.UNREACHABLE -> if (syncOk) "The hub didn't answer just now. Try again in a moment." else HubWords.DOWN + "."
            StreamsProblem.NONE -> "Checking the hub…"
        }
    }

    fun setHomeLogin(loginId: String?): Boolean {
        if (mode == Mode.NONE) { localHome = loginId; return true }
        val c = client() ?: return false
        return runCatching { c.setHomeLogin(loginId) }.isSuccess
    }

    /** A household change behind the admin PIN (the hub checks it). Null when done, else a message to show. */
    fun household(pin: String?, op: String, vararg fields: Pair<String, Any?>): String? {
        if (mode == Mode.NONE) return "No hub: this TV keeps its own logins."
        val c = client() ?: return HubWords.DOWN + "."
        val err = try { c.household(pin, op, *fields) } catch (e: Exception) { "unreachable" } ?: return null.also { runCatching { pullFromHub(c) } }
        return LeasePolicy.pinMessage(err)
    }

    /** 1.38: make the household's first PIN from this TV (the one that typed the setup code). Null when done.
     *  On the hub TV of a built-in hub it's made right here, with no request: physical presence at the hub. */
    fun createPin(newPin: String): String? {
        if (mode == Mode.SELF) return (core ?: return HubWords.DOWN + ".").createPinHere(newPin)?.let(LeasePolicy::pinMessage)
        val c = (if (mode == Mode.CLIENT) client() else null) ?: return HubWords.DOWN + "."
        val err = try { c.createPin(newPin) } catch (e: Exception) { "unreachable" } ?: return null
        return LeasePolicy.pinMessage(err)
    }

    /** 1.39: the guide's household changes and first PIN, answered as the hub's code (null when done), so the guide
     *  shows the error table's words (SetupCopy.forHubCode). "unreachable" when the hub didn't answer. */
    fun householdCode(pin: String?, op: String, vararg fields: Pair<String, Any?>): String? {
        if (mode == Mode.NONE) return "unreachable"
        val c = client() ?: return "unreachable"
        val err = try { c.household(pin, op, *fields) } catch (e: Exception) { "unreachable" } ?: return null.also { runCatching { pullFromHub(c) } }
        return err
    }
    fun createPinCode(newPin: String): String? {
        if (mode == Mode.SELF) return (core ?: return "unreachable").createPinHere(newPin)
        val c = (if (mode == Mode.CLIENT) client() else null) ?: return "unreachable"
        return try { c.createPin(newPin) } catch (e: Exception) { "unreachable" }
    }
    /** 1.39: rename for the guide's naming step, as the hub's code (name_taken, not_found, ...); null when done. */
    fun renameSelfCode(name: String): String? {
        val n = HubCore.clean(name).trim().take(40)
        if (mode != Mode.CLIENT) { deviceName = n; return null }
        val c = client() ?: return "unreachable"
        val err = try { c.renameSelf(n) } catch (e: Exception) { "unreachable" }
        if (err == null) deviceName = n
        return err
    }

    /** 1.38: the built-in hub's PIN state, for the hub TV's own Settings. Null when this TV isn't the hub. */
    fun pinSetHere(): Boolean? = if (mode == Mode.SELF) core?.pinSet() else null

    /** 1.38: the hub TV clears a forgotten PIN (the built-in hub's pin-reset). */
    fun resetPinHere() { if (mode == Mode.SELF) core?.resetPinHere() }

    /** 1.38 Add a TV: a one-time code another TV types (10 minutes). Second: the message when there's no code. */
    fun tvCode(pin: String): Pair<SyncClient.TvCode?, String?> {
        val c = (if (mode == Mode.CLIENT) client() else null) ?: return null to HubWords.DOWN + "."
        return try { c.tvCode(pin).let { (code, err) -> code to err?.let(LeasePolicy::pinMessage) } }
        catch (e: Exception) { null to LeasePolicy.pinMessage("unreachable") }
    }

    /** 1.38: rename this TV on the hub (and here). Null when done, else a message. */
    fun renameSelf(name: String): String? {
        val n = HubCore.clean(name).trim().take(40)
        if (n.isEmpty()) return "Type a name."
        if (mode != Mode.CLIENT) { deviceName = n; return null }
        val c = client() ?: return HubWords.DOWN + "."
        val err = try { c.renameSelf(n) } catch (e: Exception) { "unreachable" }
        if (err == null) deviceName = n
        return err?.let(LeasePolicy::renameMessage)
    }

    /** "Report a problem": true when the hub stored it. */
    fun sendReport(json: String): Boolean {
        if (json.toByteArray().size > 60 * 1024) return false // the hub takes at most 64 KB
        return runCatching { client()?.report(json) ?: return false; true }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- backup

    fun exportBackup(includeLogins: Boolean, passphrase: String?): String =
        Backup.export(store, if (includeLogins) loginsHere()?.takeIf { it.isNotEmpty() }?.let(::poolJson) else null, passphrase)

    /** Returns null when done, or a plan to ask about. */
    fun importBackup(json: String, passphrase: String?, choices: Map<String, String>?): ProfileMerge.Plan? {
        val contents = Backup.read(json, passphrase)
        applyingRemote = true
        val plan = try { Backup.importInto(store, contents) { choices } } finally { applyingRemote = false }
        if (plan == null) {
            contents.logins?.let { l -> PoolLogin.list(l).forEach { addLogin(it) } }
            dataVersion.value++
            onLocalChange()
        }
        return plan
    }

    // ---------------------------------------------------------------- mDNS (address discovery only)

    private val nsd by lazy { ctx.getSystemService(Context.NSD_SERVICE) as NsdManager }
    private var regListener: NsdManager.RegistrationListener? = null

    private fun registerNsd() {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("nsd-register")) return
        val c = core ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "Cats Eye hub ${deviceName.take(20)}"; serviceType = SERVICE; port = server?.port ?: PORT
            setAttribute("v", "2"); setAttribute("hub_id", c.hubId); c.replaces?.let { setAttribute("replaces", it) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); regListener = l }
    }

    private fun unregisterNsd() { regListener?.let { runCatching { nsd.unregisterService(it) } }; regListener = null }

    /** 1.39.2: the scheduler for resolve retries, give-up timers and host lookups (one daemon thread, made on first use). */
    private val nsdSched by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "hub-nsd").apply { isDaemon = true } }
    }
    /** 1.39.2: resolves found services one at a time; each answer with a home-network address joins [discovered]. */
    private val resolver by lazy { AndroidNsdPort.queue(nsd, nsdSched) { a -> answered(a) } }

    /** An mDNS answer, checked: never our own hub, home-network IP literals only (HubNet.privateUrl). */
    @androidx.annotation.VisibleForTesting
    internal fun answered(a: NsdAnswer) {
        val f = HubDiscovery.found(a) ?: return
        if (!HubDiscovery.keep(f, core?.hubId)) return
        discovered.update { DiscoveredList.answer(it, f) } // re-check R2: answers are delivered in parallel; CAS, no lost update
    }

    /** 1.39.2 item 4: the hub addresses this TV knows without mDNS (see [KnownHubs]); last_hub_url first. */
    private fun knownHubs(): List<String> =
        (listOfNotNull(sp.getString("last_hub_url", null)) + KnownHubs.parse(sp.getString("known_hub_urls", null))).distinct().filter { HubNet.privateUrl(it) }

    /** Remembers [url] as an address our hub has used or given; written only when the list changes. */
    private fun rememberHub(url: String?) {
        val cur = KnownHubs.parse(sp.getString("known_hub_urls", null))
        val next = KnownHubs.add(cur, url)
        if (next != cur) sp.edit().putString("known_hub_urls", KnownHubs.format(next)).apply()
    }

    /** 1.39 second opinion Q1-4: one discovery listener per process; the guide asking again starts no second one. */
    @Volatile private var discovering = false
    /** Tests: how often a search was asked for. */
    @Volatile @androidx.annotation.VisibleForTesting internal var searches = 0

    /**
     * 1.39 (second opinion Q1-1): what a hub at [url] says about itself before pairing: its name (in the safe set) and
     * the fingerprint of the keys it presents. Display only: the pin still comes from the signed pairing run. Null when
     * the address isn't a home-network one or nothing answers.
     */
    data class Peek(val name: String, val fingerprint: String)
    fun peek(url: String): Peek? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("hub-hello")) return null
        val u = url.trim().trimEnd('/').let { if ("://" in it) it else "http://$it" }
        if (url.isBlank() || !HubNet.privateUrl(u)) return null
        return runCatching {
            val m = SyncClient(store, transportFor(u), null).hello()
            val sp = Json.s(m, "sign_pub") ?: return null; val bp = Json.s(m, "box_pub") ?: return null
            Peek(me.proctor.shieldplayer.SetupCopy.safeHubName(Json.s(m, "name")), PairingV3.fingerprint(sp, bp))
        }.getOrNull()
    }

    /** 1.50: the person asked about a hub, so look for one (off the main thread; a search that's running goes on). */
    fun lookForHubs() { scope.launch { runCatching { discover() } } }

    @Suppress("DEPRECATION")
    fun discover() {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("nsd-discover")) return // 1.37: mDNS goes through the system daemon; never started in preview
        searches++
        if (discovering) return
        discovering = true
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            // Re-check R4: a discovery that stopped or never started can be started again (still one at a time).
            override fun onDiscoveryStopped(t: String) { discovering = false }
            override fun onStartDiscoveryFailed(t: String, e: Int) { discovering = false }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            // Re-check R5: a hub that stops answering leaves the list.
            override fun onServiceLost(i: NsdServiceInfo) {
                val n = me.proctor.shieldplayer.SetupCopy.safeHubName(i.serviceName)
                discovered.update { l -> l.filter { it.name != n } }
                i.serviceName?.let { resolver.lost(it) }
            }
            // 1.39.2: found services resolve one at a time (Android 11 refuses a second resolve with ALREADY_ACTIVE and
            // lost the first one's address on 12/19); see ResolveQueue.
            override fun onServiceFound(i: NsdServiceInfo) { resolver.found(NsdSeen(i.serviceName ?: return, i)) }
        }
        if (runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }.isFailure) discovering = false
    }

    private val recovering = AtomicBoolean(false)

    /** 1.39.1 F2: after a failed call, true when the hub can be asked again: found elsewhere, or the saved address
     *  proves itself once more (it was only slow). */
    fun reachHub(): Boolean {
        // 1.39.1 N3: the saved address is asked again while the search runs (a throwaway proof that writes nothing),
        // so a jammed address and an empty network cost the search or that proof, whichever is longer, not both.
        val c0 = client()
        val savedAnswers = java.util.concurrent.CompletableFuture.supplyAsync { c0 != null && runCatching { c0.prove() }.isSuccess }
        return when (recoverHub()) {
            Recovery.MOVED, Recovery.PROVED -> true
            // Proved once more only when no search already did it for this caller; the keys are kept then (N4).
            Recovery.NOT_FOUND -> runCatching { savedAnswers.get(10, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false) && proveSaved()
            Recovery.NONE -> false
        }
    }

    /** 1.39.1 N4: proves the saved address and keeps any keys the proving client adopted (as [syncOnce] does), so a
     *  hub with a new identity at the same address pins its new keys. True when it proved itself. */
    fun proveSaved(): Boolean {
        val cr = creds ?: return false // 1.39.1 re-check R2: the pairing this proof started with
        val c = client() ?: return false
        val ok = runCatching { c.prove() }.isSuccess
        if (ok) synchronized(this) { c.creds?.let { if (it != cr && samePairing(cr)) creds = it } }
        return ok
    }

    /** A signed forwarding note from our own hub: the new address is used only after it proves itself. */
    private fun followMove(url: String): Boolean {
        val cr = creds ?: return false
        if (mode != Mode.CLIENT || !HubNet.privateUrl(url)) return false
        rememberHub(url) // 1.39.2 item 4: our hub's signed note gave it; it's used only once it proves below
        // 1.39.1 re-check R4: one move or search at a time; a caller that finds one running waits for it.
        if (!recovering.compareAndSet(false, true)) {
            val end = System.currentTimeMillis() + HubRecovery.WAIT_MS + 8_000
            while (recovering.get() && System.currentTimeMillis() < end) Thread.sleep(100)
            return proveSaved()
        }
        try {
            val pc = SyncClient(store, transportFor(url), cr, trusted::now)
            if (runCatching { pc.prove() }.isFailure) return false
            // Re-check R3: the check and the writes together, under the lock leaveHub and joined hold.
            synchronized(this) {
                if (!samePairing(cr)) return false
                pc.creds?.let { if (it != creds) creds = it }
                hubUrl = url; needProve = false; again.set(true); contact.proved(url)
                sp.edit().putString("last_hub_url", url).apply() // re-check R5
            }
            hubAnswered()
            wake.trySend(Unit)
            return true
        } finally { recovering.set(false) }
    }

    /** 1.39.1 N5: the pairing a search started with is still this TV's (not left or paired again meanwhile). */
    private fun samePairing(cr: DeviceCreds): Boolean = mode == Mode.CLIENT && creds?.let { it.deviceId == cr.deviceId && it.secret == cr.secret } == true

    /** How [recoverHub] went: MOVED to a hub found on the network; PROVED (another caller's search finished and the
     *  hub answers); NOT_FOUND (searched, nothing); NONE (not a joined TV). */
    enum class Recovery { MOVED, PROVED, NOT_FOUND, NONE }

    private fun newAskId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(24)

    /** Tests: this TV's pairing (device id, secret and the pinned hub keys). */
    @androidx.annotation.VisibleForTesting
    internal fun pairingForTest(): DeviceCreds? = creds

    /** How this TV talks to a hub address (tests give in-memory hubs here; the app always uses HTTP). */
    @Volatile @androidx.annotation.VisibleForTesting internal var transportFor: (String) -> HubTransport = { HttpTransport(it) }

    /**
     * 1.39 (living room, 12/18): the hub's saved address didn't answer a play, a sign-in or the start check. Discovery
     * runs (if it isn't already), and for up to [HubRecovery.WAIT_MS] any hub found on the network that proves, with a
     * signed answer, that it holds this TV's key becomes the hub's address. True when it moved. One search at a time;
     * a second caller waits for it.
     */
    fun recoverHub(): Recovery {
        if (mode != Mode.CLIENT) return Recovery.NONE
        val cr = creds ?: return Recovery.NONE
        if (!recovering.compareAndSet(false, true)) {
            val end = System.currentTimeMillis() + HubRecovery.WAIT_MS + 8_000
            while (recovering.get() && System.currentTimeMillis() < end) Thread.sleep(100)
            // The other search may have moved it: one proof here, and the caller doesn't prove again (N3).
            return if (proveSaved()) Recovery.PROVED else Recovery.NONE
        }
        try {
            discover()
            // 1.39.2 item 3 and review M2: every service seen is resolved again now (failed, given up, or resolved
            // before: the hub may be back at a new address under the same name).
            val answeredAtStart = runCatching { resolver.succeeded }.getOrDefault(0)
            runCatching { resolver.resolveAgain() }
            // 1.39.1 F1: the client that proved the new address keeps the keys it adopted (a moved hub has a new
            // identity); they become this TV's pin, so sealed calls and the fingerprint follow the hub.
            var proved: SyncClient? = null
            val url = HubRecovery.find(hubUrl, { discovered.value }, hubId,
                prove = { u -> val pc = SyncClient(store, transportFor(u), cr, trusted::now); runCatching { pc.prove() }.isSuccess.also { if (it) proved = pc } },
                // 1.39.2 item 4, review M1 and re-check R3: the addresses this TV knows join once a resolve has answered
                // (and its answer is in [discovered]) since this search began, or after HubRecovery.KNOWN_AFTER_MS; mDNS
                // answers always go first, and a known try needs HubRecovery.KNOWN_MIN_LEFT_MS left.
                known = { knownHubs() }, settled = { runCatching { resolver.succeeded > answeredAtStart }.getOrDefault(true) })
                ?: return Recovery.NOT_FOUND
            // 1.39.1 N5: nothing is written if this TV left the hub or paired again while the search ran.
            // 1.39.1 re-check R3: the check and the writes under the lock leaveHub and joined hold.
            synchronized(this) {
                if (!samePairing(cr)) return Recovery.NONE
                proved?.creds?.let { if (it != creds) creds = it }
                hubUrl = url; needProve = false; again.set(true); contact.proved(url)
                sp.edit().putString("last_hub_url", url).apply()
                rememberHub(url)
            }
            hubAnswered()
            wake.trySend(Unit)
            return Recovery.MOVED
        } finally { recovering.set(false) }
    }

    /**
     * If our hub went quiet, look for it on the network. What mDNS says is only a hint: an address is used only
     * after it proves (with a signed answer) that it holds this device's key, so nothing is ever sent to an impostor.
     */
    private fun repointFromDiscovery() {
        if (mode != Mode.CLIENT) return
        val cr = creds ?: return
        val known = hubId
        val cands = discovered.value.filter { it.url != hubUrl && HubNet.privateUrl(it.url) }
            .sortedByDescending { (it.hubId == known) || (it.replaces == known) }.take(4)
        for (f in cands) {
            val ok = runCatching { SyncClient(store, transportFor(f.url), cr, trusted::now).prove() }.isSuccess
            if (ok) { hubUrl = f.url; again.set(true); return }
        }
    }
}


/** How long the sync loop waits: a minute while in use, 15 minutes when idle, backing off up to 10 minutes when the hub is down. */
object SyncPacing {
    fun nextDelay(active: Boolean, fails: Int, idleMs: Long, ioFails: Int = 0, hubDown: Boolean = false): Long = when {
        !active -> 15 * 60_000L
        ioFails == 1 -> 5_000L // review 1.22 B-S3: one quick check after a first miss
        fails > 0 && hubDown -> minOf(2 * 60_000L, 60_000L shl minOf(fails - 1, 4)) // B-S1: the badge doesn't outstay the hub
        fails > 0 -> minOf(10 * 60_000L, 60_000L shl minOf(fails - 1, 4))
        idleMs > 30 * 60_000L -> 15 * 60_000L
        else -> 60_000L
    }
}

/** "Not now" on the hub invite prompt: ask again only after 7 days. */
object InviteSnooze {
    const val DAYS = 7
    fun until(now: Long) = now + DAYS * 86_400_000L
    fun shouldAsk(snoozedUntil: Long, now: Long) = now >= snoozedUntil
}

/**
 * 1.17: a TV's default name on the hub. Two Shields both called "SHIELD Android TV" made `catseye status` and
 * `feeds allow` ambiguous. The name the viewer gave the TV in its own settings wins; else the model plus the last
 * four of this TV's hub device id ("SHIELD Android TV 7f3a").
 */
object DeviceNames {
    fun default(systemName: String?, model: String?, deviceId: String): String {
        val m = model?.trim()?.takeIf { it.isNotBlank() } ?: "TV"
        val sys = systemName?.trim()?.takeIf { it.isNotBlank() && !it.equals(m, ignoreCase = true) }
        if (sys != null) return HubCore.clean(sys)
        val tail = deviceId.filter { it.isLetterOrDigit() }.takeLast(4)
        return HubCore.clean(if (tail.isEmpty()) m else "$m $tail")
    }
}


/** 1.17: signing in through the home hub after joining it (the fresh-install bug on the spare Shield). */
/**
 * H2 (1.17): logins this TV got from the hub (household sign-in, any lease, or one it shared into the pool). Such a
 * login never plays once the hub has said no. 1.50: when the hub can't be reached at all, it plays if the TV service says
 * it's free ([SyncManager.playAway]), never as a second connection beside another TV. A login typed in by hand that
 * never came from or went to the hub plays either way. Only a hash of provider host and username is kept.
 */
object HubLogins {
    fun key(server: String, username: String): String {
        val host = LeasePolicy.hostOf(server) ?: server.trim().lowercase()
        val d = java.security.MessageDigest.getInstance("SHA-256").digest("$host\n$username".toByteArray())
        return d.take(16).joinToString("") { "%02x".format(it) }
    }
    fun key(c: Credentials) = key(c.server, c.username)

    /** What to play when the hub gave no lease and that's its answer: the own login unleased, unless it came from the hub ([no] then). */
    fun whenRefused(own: Credentials, fromHub: Set<String>, no: SyncManager.Access.Busy, play: Credentials = own): SyncManager.Access =
        if (key(own) in fromHub || key(play) in fromHub) no
        else SyncManager.Access.Ok(play, null, null)
}

object HubSignIn {
    sealed interface Result {
        data class Got(val creds: Credentials) : Result
        data object NoLogins : Result
        data object AllInUse : Result
        data object Unreachable : Result
        /** The hub answered and said no (not paired any more, say). */
        data object Refused : Result
        /** 1.39.1 N1: our own (retired) hub says it moved to [url]. */
        data class Moved(val url: String) : Result
    }

    /** Leases one login from the pool to read it, gives the lease straight back, and says how it went. */
    fun signIn(c: SyncClient, askId: String? = null, creds: (PoolLogin) -> Credentials = { it.creds() }): Result {
        // 1.39.1 F6: only a call that got no answer is "unreachable"; a refusal is the hub answering. N1: our retired
        // hub's signed forwarding note is a move to follow, not a refusal. A hub that couldn't prove itself
        // (HubUntrusted, an IOException) is unreachable: the search looks for the real one.
        val r = try { c.lease("signin", askId = askId) } catch (e: HubMoved) { return Result.Moved(e.url) }
            catch (e: IOException) { return Result.Unreachable } catch (e: Exception) { return Result.Refused }
        return when (r) {
            is SyncClient.LeaseResult.NoLogins -> Result.NoLogins
            is SyncClient.LeaseResult.Busy, SyncClient.LeaseResult.DeviceLimit -> Result.AllInUse
            is SyncClient.LeaseResult.Got -> { runCatching { c.release(r.leaseId) }; Result.Got(creds(r.login)) }
            // A "signin" lease never preempts (PREEMPT_PURPOSES on the hub); if a hub ever answers pending, give it back.
            is SyncClient.LeaseResult.Pending -> { runCatching { c.release(r.leaseId) }; Result.AllInUse }
        }
    }

    /** Whether to try: the TV just joined and has no login of its own (it's on the sign-in screen). */
    fun shouldTry(joined: Boolean, hasOwnLogin: Boolean, onSignInScreen: Boolean) = joined && !hasOwnLogin && onSignInScreen

    /** What the sign-in screen says when it can't (the form stays, as "Use a different login"). */
    fun message(r: Result, hub: String): String? = when (r) {
        is Result.Got -> null
        Result.NoLogins -> "Your home hub ($hub) has no logins yet. Add one with `catseye logins add`, or sign in here."
        Result.AllInUse -> "Every login on your home hub ($hub) is in use right now. Try again when a stream stops, or sign in here."
        Result.Unreachable -> "Couldn't reach your home hub ($hub). Sign in here, or try again."
        Result.Refused -> "Your home hub ($hub) turned this TV away. Pair it again in Settings > Hub and sync, or sign in here."
        is Result.Moved -> "Couldn't reach your home hub ($hub). Sign in here, or try again."
    }

    /** 1.39: the same answers in the error table's words, each with a next step (Try again on the sign-in screen). */
    fun err(r: Result): me.proctor.shieldplayer.SetupCopy.Err? = when (r) {
        is Result.Got -> null
        Result.NoLogins -> me.proctor.shieldplayer.SetupCopy.NO_LOGINS
        Result.AllInUse -> me.proctor.shieldplayer.SetupCopy.ALL_BUSY
        Result.Unreachable -> me.proctor.shieldplayer.SetupCopy.HUB_LOST
        Result.Refused -> me.proctor.shieldplayer.SetupCopy.HUB_REFUSED
        is Result.Moved -> me.proctor.shieldplayer.SetupCopy.HUB_LOST
    }

    fun signedInNote(hub: String) = "Signed in through your home hub ($hub)"
}

/**
 * 1.39 (living room, 12/18): finding the hub again when its saved address stops answering. An mDNS answer is only a
 * hint: an address is used only after [find]'s prove says it holds this TV's key (the same rule as before), so a
 * look-alike hub on the network gets nothing.
 */
object HubRecovery {
    const val WAIT_MS = 5_000L
    const val MAX_TRIES = 4

    /** Review M1: known addresses wait this long for discovery to answer first (unless a resolve finishes sooner). */
    const val KNOWN_AFTER_MS = 1_200L
    /** Review M1: at most this many of the [MAX_TRIES] go to known addresses, so an mDNS answer always gets a try. */
    const val MAX_KNOWN_TRIES = 2
    /** Re-check R3: a known address is tried only with this much left (a dead one costs a connect timeout,
     *  HttpTransport.QUICK_CONNECT_MS), so it can't run past the deadline while an mDNS answer arrives. */
    const val KNOWN_MIN_LEFT_MS = 3_500L

    /**
     * The first found hub, other than [current], that proves itself, waiting up to [waitMs] for answers to arrive.
     * 1.39.2 item 4: the [known] addresses (where this TV's hub has been, or what it said) are tried too, but only after
     * [settled] (a resolve answered since the search began) or [KNOWN_AFTER_MS], with [KNOWN_MIN_LEFT_MS] still left,
     * at most [MAX_KNOWN_TRIES] of them, and
     * the list is read again before every try so a fresh mDNS answer always goes next (review M1). Each proves first.
     */
    fun find(current: String?, found: () -> List<SyncManager.Found>, knownId: String?, prove: (String) -> Boolean,
             waitMs: Long = WAIT_MS, sleep: (Long) -> Unit = { Thread.sleep(it) }, now: () -> Long = System::currentTimeMillis,
             known: () -> List<String> = { emptyList() }, settled: () -> Boolean = { true }): String? {
        val start = now()
        val end = start + waitMs
        val tried = HashSet<String>()
        var knownTries = 0
        while (true) {
            // 1.39.1 F3: the deadline is checked before each try, and at most [MAX_TRIES] addresses are tried in all,
            // so a list of dead or made-up hubs can't hold a play for long.
            if (now() >= end || tried.size >= MAX_TRIES) return null
            val next = found().sortedByDescending { (it.hubId == knownId) || (it.replaces == knownId) }.map { it.url }
                .firstOrNull { it != current && it !in tried && HubNet.privateUrl(it) }
                ?: if (knownTries < MAX_KNOWN_TRIES && end - now() >= KNOWN_MIN_LEFT_MS && (settled() || now() >= start + KNOWN_AFTER_MS))
                    runCatching(known).getOrDefault(emptyList()).firstOrNull { it != current && it !in tried && HubNet.privateUrl(it) }
                        ?.also { knownTries++ }
                else null
            if (next == null) { sleep(200); continue }
            tried += next
            if (prove(next)) return next
        }
    }
}

/** 1.39 re-check R5: the hubs found on the network, most recently answering first, at most [SyncManager.MAX_FOUND]. */
object DiscoveredList {
    fun answer(cur: List<SyncManager.Found>, f: SyncManager.Found): List<SyncManager.Found> =
        (listOf(f) + cur.filter { it.url != f.url }).take(SyncManager.MAX_FOUND)
}

/**
 * 1.18 (recheck N6): when this TV must stop on a lease. The hub's deadline runs from when it handled the request,
 * which is never earlier than when this TV sent it, so timing from the send is the conservative side.
 */
object LeaseClock {
    fun deadline(sentAtMs: Long, ttlMs: Long): Long = sentAtMs + ttlMs
}

/**
 * 1.22 item 3: one wording everywhere the home hub doesn't answer, said once and quietly, with what still works.
 * "Can't reach your home hub" leads every message; what follows says what still works or what waits.
 */
object HubWords {
    const val DOWN = "Can't reach your home hub"
    /** Browse screens with rows: the rows shown are the ones this TV saved. */
    const val ROWS_SAVED = "$DOWN \u00B7 showing rows saved on this TV"
    /** The badge's second line (ROWS_SAVED split in two so it stays clear of the hero's text). */
    const val SAVED_ROWS = "Showing rows saved on this TV"
    /** Browse screens with no rows to show. */
    const val ROWS_EMPTY = "$DOWN, and this TV has nothing saved for here yet. It keeps trying by itself."
    const val RETRY = "Try again"
    /** Review 1.22 B-S3: the first miss, while the quick second try is pending. */
    const val CHECKING = "Checking your home hub\u2026"
    const val RETRY_FAILED = "$DOWN yet. It keeps trying by itself."
    const val RETRY_OK = "Your home hub is back."
}
