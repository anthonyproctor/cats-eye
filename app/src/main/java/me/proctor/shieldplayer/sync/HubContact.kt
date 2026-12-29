package me.proctor.shieldplayer.sync

/**
 * 1.50: whether the hub's address still counts as our hub's. An address on the home network means nothing on another one:
 * a TV taken on a trip could find some other device at the hub's old address. Requests are signed, but what they carry
 * (titles, what's playing, the provider's host) can be read by whoever answers there. So such a request goes out only
 * to an address that has given an answer signed with this TV's key, on this network, with no failed contact since and
 * not too long ago. Otherwise [SyncClient] has the hub prove itself first (GET /v1/prove, which carries nothing). At
 * home that's one small request after the app starts or a contact fails, and none in between.
 *
 * [net]: this TV's address on its network; another one is another network. In memory only.
 */
class HubContact(private val net: () -> String?, private val now: () -> Long = System::currentTimeMillis) {
    private var url: String? = null
    private var provedOn: String? = null
    private var at = 0L

    /** [to] gave an answer signed with this TV's key (or just paired with it). */
    @Synchronized fun proved(to: String) { val n = net(); url = to; provedOn = n; at = now() }
    /** No answer from [to], or one that wasn't our hub's. */
    @Synchronized fun lost(to: String) { if (url == to) url = null }
    @Synchronized fun needsProof(to: String): Boolean = url != to || provedOn == null || now() - at !in 0..STALE_MS || provedOn != net()

    companion object {
        /** Longer than the slowest sync (15 minutes idle), so a TV that stays home isn't asked for more. */
        const val STALE_MS = 20 * 60_000L
        /** These carry a lease id and nothing else, so they never wait for a proof (the heartbeat keeps its pace). */
        val ID_ONLY = setOf("/v1/lease/heartbeat", "/v1/lease/claim", "/v1/lease/release")
    }
}
