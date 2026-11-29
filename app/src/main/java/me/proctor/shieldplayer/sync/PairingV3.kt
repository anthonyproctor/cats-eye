package me.proctor.shieldplayer.sync

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Protocol v3 pairing and hub identity (docs/design/pairing-v3.md). Byte for byte the same as hub/catseye_hub.py;
 * PairingV3Test asserts the same vectors as the hub's tests.
 *
 * - SPEKE (ISO/IEC 11770-4) over the RFC 3526 2048-bit MODP group: the generator comes from the one-time code, so
 *   a recorded exchange, a rogue hub or a rogue TV gets at most one online guess per run and nothing to search
 *   offline. Modular exponentiation is BigInteger.modPow with a fresh exponent per run.
 * - The hub's P-256 identity: a signing key (ECDSA over the pairing transcript) and a box key (ECIES for secrets
 *   in requests). Devices pin both at pairing; the fingerprint is 64 bits of SHA-256 over both.
 * - Platform crypto only (JCA: SHA-256/512, HMAC, EC, ECDSA, ECDH, AES-GCM), available from API 26.
 */
object PairingV3 {
    val P = BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD" +
        "3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F" +
        "24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552" +
        "BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E86039B2783A2EC07A28FB5C55DF0" +
        "6F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA051015728E5A8AACAA68FFFFFFFFFFFFFFFF", 16)
    val Q: BigInteger = P.subtract(BigInteger.ONE).shiftRight(1)
    const val LEN = 256
    const val EXP_BITS = 320

    private fun sha512(s: String) = MessageDigest.getInstance("SHA-512").digest(s.toByteArray())
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256")); parts.forEach { update(it) }; doFinal()
    }

    fun generator(code: String, kind: String, sid: String): BigInteger {
        val h = (0 until 5).map { sha512("catseye-pake-v3|$it|$kind|$sid|$code") }.reduce { a, b -> a + b }
        val g = BigInteger(1, h).mod(P).modPow(BigInteger.valueOf(2), P)
        require(g > BigInteger.ONE) { "bad generator" }
        return g
    }

    fun valid(y: BigInteger) = y > BigInteger.ONE && y < P.subtract(BigInteger.ONE) && y.modPow(Q, P) == BigInteger.ONE

    fun enc(y: BigInteger): String {
        val raw = y.toByteArray().let { if (it.size > LEN) it.copyOfRange(it.size - LEN, it.size) else it }
        return HubSig.hex(ByteArray(LEN - raw.size) + raw)
    }

    fun dec(s: String?): BigInteger? {
        if (s == null || s.length != 2 * LEN || !s.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return BigInteger(s, 16).takeIf { valid(it) }
    }

    /** One side of one SPEKE run. */
    class Run(code: String, kind: String, sid: String, random: SecureRandom = SecureRandom()) {
        private val x = BigInteger(EXP_BITS, random).setBit(EXP_BITS - 1)
        val public: BigInteger = generator(code, kind, sid).modPow(x, P)
        val publicHex = enc(public)
        fun shared(peer: BigInteger): ByteArray {
            val z = peer.modPow(x, P)
            require(z > BigInteger.ONE && z != P.subtract(BigInteger.ONE)) { "bad peer value" }
            return enc(z).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
    }

    fun transcript(kind: String, sid: String, a: String, b: String, hubId: String, signPub: String, boxPub: String) =
        sha256("catseye-v3|$kind|$sid|$a|$b|$hubId|$signPub|$boxPub".toByteArray())

    class Keys(val devConfirm: String, val hubKey: ByteArray, val seal: ByteArray)

    fun keys(z: ByteArray, t: ByteArray) = Keys(HubSig.hex(hmac(z, "dev-confirm".toByteArray(), t)), hmac(z, "hub-confirm".toByteArray(), t), hmac(z, "seal".toByteArray(), t))

    fun doneMac(hubKey: ByteArray, t: ByteArray, deviceId: String?, hubId: String?, role: String?, secretEnc: String?) =
        HubSig.hex(hmac(hubKey, t + "|$deviceId|$hubId|$role|$secretEnc".toByteArray()))

    fun fingerprint(signPub: String, boxPub: String): String =
        HubSig.hex(sha256("catseye-hub-v3|$signPub|$boxPub".toByteArray())).take(16).uppercase().chunked(4).joinToString(" ")

    // ---------------------------------------------------------------- P-256 identity

    private val b64 = Base64.getEncoder()
    private val unb64 = Base64.getDecoder()

    fun newKeyPair(): java.security.KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    fun spki(pub: PublicKey): String = b64.encodeToString(pub.encoded)
    fun pkcs8(priv: PrivateKey): String = b64.encodeToString(priv.encoded)
    fun loadPublic(s: String?): ECPublicKey? = runCatching {
        (KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64.decode(s!!))) as ECPublicKey).takeIf { it.params.curve.field.fieldSize == 256 }
    }.getOrNull()
    fun loadPrivate(s: String): PrivateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(unb64.decode(s)))

    fun sign(priv: PrivateKey, data: ByteArray): String = b64.encodeToString(Signature.getInstance("SHA256withECDSA").run { initSign(priv); update(data); sign() })
    fun verify(signPub: String?, data: ByteArray, sig: String?): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run { initVerify(loadPublic(signPub)!!); update(data); verify(unb64.decode(sig!!)) }
    }.getOrDefault(false)

    // ---------------------------------------------------------------- "ecs1": secrets sealed to the pinned box key

    fun aad(path: String, nonce: String) = "${path.substringBefore('?')}|$nonce".toByteArray()

    /** HKDF-SHA256 (RFC 5869), one block (32 bytes) is all ecs1 needs. */
    fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, len: Int = 32): ByteArray {
        val prk = hmac(salt, ikm)
        var t = ByteArray(0); val out = ArrayList<Byte>()
        var i = 1
        while (out.size < len) { t = hmac(prk, t, info, byteArrayOf(i.toByte())); out.addAll(t.toList()); i++ }
        return out.take(len).toByteArray()
    }

    private fun point(pub: ECPublicKey): ByteArray {
        fun fix(b: BigInteger) = b.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
        return byteArrayOf(4) + fix(pub.w.affineX) + fix(pub.w.affineY)
    }

    private fun ecdh(priv: PrivateKey, pub: PublicKey): ByteArray = KeyAgreement.getInstance("ECDH").run { init(priv); doPhase(pub, true); generateSecret() }

    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(aad); doFinal(data) }

    fun seal(boxPub: String, plain: ByteArray, aad: ByteArray, random: SecureRandom = SecureRandom()): String {
        val pub = loadPublic(boxPub) ?: throw HubUntrusted("No pinned hub key. Pair again.")
        val eph = newKeyPair()
        val ephPoint = point(eph.public as ECPublicKey)
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val key = hkdf(ephPoint, ecdh(eph.private, pub), "catseye-ecs1|".toByteArray() + aad)
        return "ecs1." + Base64.getUrlEncoder().withoutPadding().encodeToString(ephPoint + iv + gcm(Cipher.ENCRYPT_MODE, key, iv, aad, plain))
    }

    fun open(boxPriv: PrivateKey, boxPubOfPriv: ECPublicKey, token: String?, aad: ByteArray): ByteArray? = runCatching {
        if (token == null || !token.startsWith("ecs1.") || token.length > 400_000) return null
        val raw = Base64.getUrlDecoder().decode(token.removePrefix("ecs1."))
        if (raw.size < 65 + 12 + 16 || raw[0] != 4.toByte()) return null
        val ephPoint = raw.copyOfRange(0, 65)
        val spec = ECPublicKeySpec(ECPoint(BigInteger(1, ephPoint.copyOfRange(1, 33)), BigInteger(1, ephPoint.copyOfRange(33, 65))), boxPubOfPriv.params)
        val peer = KeyFactory.getInstance("EC").generatePublic(spec)  // the provider rejects points off the curve
        val key = hkdf(ephPoint, ecdh(boxPriv, peer), "catseye-ecs1|".toByteArray() + aad)
        gcm(Cipher.DECRYPT_MODE, key, raw.copyOfRange(65, 77), aad, raw.copyOfRange(77, raw.size))
    }.getOrNull()

    /** A device's pinned view of its hub. */
    data class Pin(val signPub: String, val boxPub: String) { val fingerprint get() = fingerprint(signPub, boxPub) }

    /** The client side of a run: checks the hub's identity signature over the transcript; throws [HubUntrusted]. */
    class Answer(val pin: Pin, val hubId: String, val name: String?, val t: ByteArray, val keys: Keys)

    fun finish(kind: String, sid: String, run: Run, m: Map<*, *>): Answer {
        val b = dec(Json.s(m, "b")); val sign = Json.s(m, "sign_pub"); val box = Json.s(m, "box_pub"); val hub = Json.s(m, "hub_id")
        if (b == null || Json.s(m, "sid") != sid || hub == null || loadPublic(sign) == null || loadPublic(box) == null)
            throw HubUntrusted("That hub's answer wasn't a pairing answer. Not paired.")
        val t = transcript(kind, sid, run.publicHex, Json.s(m, "b")!!, hub, sign!!, box!!)
        if (!verify(sign, t, Json.s(m, "sig"))) throw HubUntrusted("That hub didn't sign its answer. Not paired.")
        return Answer(Pin(sign, box), hub, Json.s(m, "name"), t, keys(run.shared(b), t))
    }

    /** The hub's last message: it proves it knew the code, then the secret opens. */
    fun openDone(a: Answer, done: Map<*, *>): PairInfo {
        val did = Json.s(done, "device_id"); val role = Json.s(done, "role"); val enc = Json.s(done, "secret_enc")
        if (Json.s(done, "hub_id") != a.hubId || !HubSig.eq(doneMac(a.keys.hubKey, a.t, did, a.hubId, role, enc), Json.s(done, "mac")))
            throw HubUntrusted("That hub doesn't know the code. Not paired.")
        val secret = enc?.let { Hsc1.decrypt(a.keys.seal, it) }?.let { String(it) } ?: throw HubUntrusted("That hub's answer didn't decrypt. Not paired.")
        return PairInfo(DeviceCreds(did ?: throw HubUntrusted(), secret, a.hubId, a.pin.signPub, a.pin.boxPub), Json.s(done, "name") ?: a.name, role)
    }
}
