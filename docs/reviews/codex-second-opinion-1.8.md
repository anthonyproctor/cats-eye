Found 4 HIGH and 10 MEDIUM issues. No CRITICAL finding.

Android paths below are relative to app/src/main/java/me/proctor/shieldplayer/. Files were not modified. In-memory Python probes confirmed invite impersonation and unauthenticated name accumulation; Android findings are from source inspection.

1. HIGH — Rogue discovery can steal a paired TV’s token and provider logins.

Locations: sync/SyncManager.kt:515–519, sync/SyncManager.kt:150–157, sync/MiniHttp.kt:83–91.

Scenario: A LAN attacker advertises the legitimate hub’s public hub_id or claims to replace it. After a connection failure, the TV switches addresses without authenticating the replacement and sends its existing bearer token. The attacker can replay that token against the legitimate hub’s /v1/secrets endpoint. An unauthenticated “moved” response also changes the destination, including to a public address. Source-IP filtering on the server does not protect these outbound requests.

Fix: Pin a hub public key during verified pairing and authenticate connections before sending tokens. Require authenticated migration statements binding the replacement key and address. Treat mDNS only as address discovery; validate destination addresses and redirects separately.

2. HIGH — Invitations authenticate a device name, not the intended device.

Locations: hub/catseye_hub.py:403–440, hub/catseye_hub.py:287–288.

Scenario: An unpaired LAN host requests /v1/invites?name=Living%20room, receives the invite ID, and accepts using the same self-declared name. It immediately receives a token capable of reading every provider login. Unnamed invitations require no name guessing. The legitimate TV’s confirmation is not enforced by the hub.

Validation: An in-memory request sequence returned 200 for attacker acceptance and 200 for reading synthetic secrets.

Fix: Bind invitations to a device public key verified through a separate confirmation/code exchange. Do not expose a redeemable bearer capability through unauthenticated enumeration.

3. HIGH — Stored XSS in the setup page through provider categories and synced identifiers.

Locations: app/src/main/assets/setup.html:245–246, app/src/main/assets/setup.html:275; sync/SetupServer.kt:91.

Scenario: Category names are HTML-escaped and interpolated into inline JavaScript handlers. HTML entity decoding restores apostrophes before JavaScript executes; the subsequent apostrophe replacement does not fix this because esc() already converted them to entities. A malicious provider category can execute code when its checkbox is used. Synced profile/login IDs are also inserted without appropriate escaping. The script runs with the authenticated setup session, and the CSP explicitly permits inline scripts.

Fix: Build elements with DOM APIs, put display values in textContent, and attach handlers with addEventListener closures. Remove inline handlers and use a nonce-based script policy.

4. HIGH — Unauthenticated connections can exhaust TV/hub resources before authorization.

Locations: sync/MiniHttp.kt:35–38, sync/MiniHttp.kt:50–68; PhoneSignInServer.kt:49–52; hub/catseye_hub.py:573–578, hub/catseye_hub.py:768.

Scenario: Every accepted connection creates a thread. MiniHttp allocates and reads bodies before checking source IP or authentication, allowing concurrent 8 MB setup bodies. Slow clients can keep reads alive by trickling bytes within the per-read timeout. The Python server has neither bounded workers nor a request timeout here; negative Content-Length also reaches read(-1). Public-IP rejection happens too late to prevent resource consumption on an exposed hub.

Fix: Check peer addresses immediately after accept, use bounded workers/connections, enforce total request deadlines, reject invalid lengths, and apply small pre-authentication body limits. Close active sockets when stopping the server.

5. MEDIUM — Fake hub invitations can upload the TV’s existing credentials.

Locations: sync/SyncManager.kt:201–219, sync/SyncManager.kt:244–255, sync/SyncManager.kt:363–372.

Scenario: A rogue LAN hub advertises itself and offers an invitation with a convincing household name. If the viewer accepts the prompt, finishJoin automatically uploads the TV’s existing provider pool and potentially OpenSubtitles credentials. The displayed name and invitation do not prove the hub’s identity.

Fix: Verify the hub’s identity through a code/fingerprint exchange before joining. Make uploading existing credentials a separate, explicit choice after verification.

6. MEDIUM — Sync acknowledgement can retain dirty records and overwrite concurrent edits.

Locations: sync/SyncClient.kt:33–36; sync/Records.kt:129–135.

Scenario: After clock correction, adopt() changes the local timestamp, then pushed() compares against the original record and fails to clear its dirty flag. A slow-clock device can repeatedly resend and advance the timestamp of unchanged data. Separately, a local edit between the equality check at SyncClient.kt:33 and adopt() is overwritten unconditionally.

Fix: Apply the response and acknowledge the sent versions in one RecordStore transaction. Compare against the original sent version under the store lock, preserve intervening edits, and clear acknowledged dirty entries even when the hub corrected their timestamps.

7. MEDIUM — Moving hubs can permanently skip updates because cursors belong to the old hub.

Locations: sync/SyncManager.kt:152, sync/SyncManager.kt:519; sync/HubCore.kt:211; hub/catseye_hub.py:501; sync/SyncClient.kt:27.

Scenario: The old hub may have sequence 10,000 but only 100 surviving records. Import assigns new sequence numbers, while clients retain their old cursors. An offline TV following the move sends cursor 10,000 and receives no imported records. Although its cursor subsequently decreases, the missing records are already behind that new cursor and remain unseen.

Fix: Scope cursors to a hub generation. Reset the cursor and request a complete merge when following a replacement, or preserve a compatible change-log generation through migration.

8. MEDIUM — Cancelling playback during acquisition leaks a permanently renewing lease.

Locations: sync/SyncManager.kt:415–432; ui/PlayerScreen.kt:211–212; ui/VodPlayerScreen.kt:358–359; ui/MultiviewScreen.kt:201–206.

Scenario: The viewer leaves or changes channels while blocking acquire() runs inside withContext(IO). Acquisition can complete and launch a heartbeat in the application-wide scope after the caller is cancelled. The result is never assigned to leaseId, so disposal cannot release it. The unused login remains occupied indefinitely.

Fix: Make acquisition cancellation-safe, with guaranteed release if ownership is not delivered to the player. Start renewal only after ownership transfer, and tie the renewal job to that playback session’s lifetime.

9. MEDIUM — Heartbeat failure frees a login while its stream continues playing.

Locations: sync/SyncManager.kt:430; sync/SyncClient.kt:107; hub/catseye_hub.py:463–481.

Scenario: An IOException terminates the heartbeat coroutine; an HTTP refusal breaks its loop. Neither informs the player. After 45 seconds the hub can lease the login again while the first TV continues streaming. Provider availability checks are best-effort and can fail or lag.

Fix: Track the last confirmed lease deadline, retry transient failures within it, and stop or reacquire playback before ownership expires. Notify the player on lease loss.

10. MEDIUM — Concurrent secret updates silently lose logins and keys.

Locations: sync/SyncManager.kt:367–372, sync/SyncManager.kt:393–399; hub/catseye_hub.py:289–290; hub/catseye_cli.py:272–295.

Scenario: Two TVs or CLI sessions read the same pool, independently add a login, and PUT complete replacements. The second write discards the first addition. The same race can restore a removed login or overwrite unrelated keys. Serializing individual hub requests does not make this read/modify/write sequence atomic.

Fix: Provide atomic operations per login/key, or version the secrets document and require conditional updates with conflict retries.

11. MEDIUM — The Android hub keeps plaintext copies of its encrypted login pool.

Locations: sync/SyncManager.kt:64, sync/SyncManager.kt:379, sync/SyncManager.kt:398.

Scenario: Although HubCore encrypts its secrets, pullSecrets() and savePool() store the complete provider pool as plaintext JSON in shared_prefs/sync.xml, including when the TV is the hub. Copying that preferences file exposes passwords without obtaining hub.key.

Fix: Encrypt the local pool as well, preferably using an Android Keystore-backed key. Migrate and remove existing plaintext values. Account for other credential copies when stating the at-rest protection guarantee.

12. MEDIUM — Unauthenticated invite polling grows hub memory without a bound.

Locations: hub/catseye_hub.py:403–407; hub/catseye_hub.py:313.

Scenario: A LAN host repeatedly polls invites with distinct names. Every name remains in unpaired_seen indefinitely; there is no TTL, count limit, or polling rate limit. Admin listing then serializes the entire collection.

Validation: One source address inserted 1,000 retained names without authentication.

Fix: Apply per-source request limits and maintain a bounded, expiring collection. Periodically prune stale pairing-attempt entries too.

13. MEDIUM — Artwork caching has no disk budget or eviction.

Locations: Images.kt:66–69.

Scenario: The seven-day TTL only determines whether an individual file is reusable; it never deletes unused files. Browsing a 14,000-title catalog can accumulate gigabytes of artwork, with more files when provider URLs change. This can exhaust storage on TV sticks and disrupt persistence and updates.

Fix: Enforce a disk-byte budget with LRU eviction and periodic expiry cleanup. Remove obsolete entries independently of whether their URLs are requested again.

14. MEDIUM — CLI exports can write passwords into an existing world-readable file.

Location: hub/catseye_cli.py:443–446.

Scenario: Exporting with --with-logins to an existing mode-0644 file truncates and rewrites that file without changing its permissions. The 0600 argument only applies when creating a new file. Other local users can read the passwords despite the success message saying otherwise.

Fix: Create a fresh mode-0600 temporary file, write and flush it, then atomically replace the destination. Reject symlinks or handle them explicitly.

I did not establish an exploitable updater signer/downgrade bypass, exported-component privilege escalation, or direct application logging of provider stream URLs. Python public IPv4, mapped-public IPv4, and public IPv6 rejection passed the in-memory checks. The setup cookie’s SameSite protection does not address the XSS above; neither setup nor hub handlers validate Host for DNS-rebinding defense.
