package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.BuildConfig
import java.io.IOException

/**
 * 1.50: where the household's copy is kept. The only thing the sync engine knows about storage, so another service could
 * take Google Drive's place. Everything blocks and throws a [CloudError]; nothing here may run on the main thread.
 */
interface CloudStore {
    /** [md5]: null when the service didn't say. [modified] and [created] are the service's own times, in ms. */
    data class Item(val id: String, val name: String, val md5: String?, val size: Long, val modified: Long, val created: Long)
    /** [id] names the account for good (an email can change). */
    data class Account(val email: String?, val id: String)

    /**
     * Every file this app made, all pages, wherever the owner has moved it. The files are ordinary ones the owner can see: one in the bin is gone, here and in
     * [read] and [update] ([CloudError.Missing]), and one that somebody else shared is never there. [Item.name] is what this app called it, whatever it's called now.
     */
    fun list(): List<Item>
    fun read(id: String, maxBytes: Int): ByteArray
    /** Ids for files still to be made, so a create that timed out can be tried again without making a second file. */
    fun newIds(n: Int): List<String>
    /** Already there counts as success, and what's there afterwards is [body]. */
    fun create(id: String, name: String, body: ByteArray): Item
    fun update(id: String, body: ByteArray): Item
    /** Already gone counts as success. */
    fun delete(id: String)
    fun account(): Account
}

/**
 * What can go wrong, in the few kinds the app acts on. The message is only the kind's name: never the service's words, an
 * address, an id or a token, so any of these can be logged as it is.
 */
sealed class CloudError(val kind: String) : IOException(kind) {
    /** No answer, a server fault, or something in between answering for Google (a hotel's sign-in page). */
    class Offline(val waitMs: Long = 0) : CloudError("Offline")
    class SignInEnded : CloudError("SignInEnded")
    class Full : CloudError("Full")
    class SlowDown(val waitMs: Long = 0) : CloudError("SlowDown")
    /** The service says no, and trying again or signing in again won't change it. */
    class Blocked : CloudError("Blocked")
    class Missing : CloudError("Missing")
    /** An answer that makes no sense, or is over a limit. */
    class Broken : CloudError("Broken")
    /** 1.51: nothing the service said: this TV ran out of memory over it. */
    class NoMemory : CloudError("NoMemory")
}

/** Whether this build can use Google at all. Without an ID (every ordinary build) nothing about Google shows or runs. */
object CloudBuild {
    /** Tests of the screens only: an app ID, a secret, and the local server standing in for Google. */
    internal class Pretend(val id: String, val secret: String, val server: String)
    @Volatile internal var pretend: Pretend? = null

    val id: String get() = pretend?.id ?: BuildConfig.GOOGLE_ID
    val secret: String get() = pretend?.secret ?: BuildConfig.GOOGLE_SECRET
    val on: Boolean get() = id.isNotEmpty() && secret.isNotEmpty()
    /** The way to Google; to the local server while a test pretends. */
    fun http(onTime: (Long, Long) -> Unit = { _, _ -> }, seen: (String, Int) -> Unit = { _, _ -> }): GoogleHttp = pretend?.server?.let { GoogleHttp(it, it, onTime, seen) } ?: GoogleHttp(onTime, seen)
}
