package me.proctor.shieldplayer.sync

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * "hsc1": the cipher shared by the app and the standard-library-only Python hub (Python has no AES built in).
 * Encrypt-then-MAC with HMAC-SHA256 as the PRF: keystream block i = HMAC(encKey, nonce || i as 8-byte big endian),
 * tag = HMAC(macKey, "hsc1" || nonce || ciphertext). encKey = HMAC(key, "enc"), macKey = HMAC(key, "mac").
 * Output: "hsc1." + base64url(nonce(16) || ciphertext || tag(32)).
 */
object Hsc1 {
    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { m.update(it) }
        return m.doFinal()
    }

    private fun stream(encKey: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var i = 0L
        var off = 0
        while (off < data.size) {
            val ctr = ByteArray(8) { b -> (i ushr (56 - 8 * b)).toByte() }
            val block = hmac(encKey, nonce, ctr)
            for (j in block.indices) { if (off + j >= data.size) break; out[off + j] = (data[off + j].toInt() xor block[j].toInt()).toByte() }
            off += block.size; i++
        }
        return out
    }

    fun encrypt(key: ByteArray, plain: ByteArray, nonce: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): String {
        val enc = hmac(key, "enc".toByteArray()); val mac = hmac(key, "mac".toByteArray())
        val ct = stream(enc, nonce, plain)
        val tag = hmac(mac, "hsc1".toByteArray(), nonce, ct)
        return "hsc1." + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + ct + tag)
    }

    fun decrypt(key: ByteArray, token: String): ByteArray? {
        if (!token.startsWith("hsc1.")) return null
        val raw = runCatching { Base64.getUrlDecoder().decode(token.removePrefix("hsc1.")) }.getOrNull() ?: return null
        if (raw.size < 48) return null
        val nonce = raw.copyOfRange(0, 16); val ct = raw.copyOfRange(16, raw.size - 32); val tag = raw.copyOfRange(raw.size - 32, raw.size)
        val enc = hmac(key, "enc".toByteArray()); val mac = hmac(key, "mac".toByteArray())
        if (!MessageDigest.isEqual(tag, hmac(mac, "hsc1".toByteArray(), nonce, ct))) return null
        return stream(enc, nonce, ct)
    }

    /** A transfer key both hubs can derive from the token they share during a move. */
    fun transferKey(token: String) = hmac(token.toByteArray(), "catseye-move-v1".toByteArray())

    fun sha256Hex(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Passphrase encryption for backups that include logins: PBKDF2-HMAC-SHA256 then AES-256-GCM. */
object Passphrase {
    const val ITERATIONS = 210_000

    fun encrypt(pass: String, plain: ByteArray, iterations: Int = ITERATIONS): Map<String, Any> {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(pass, salt, iterations), GCMParameterSpec(128, iv))
        val b64 = Base64.getEncoder()
        return mapOf("kdf" to "pbkdf2-sha256", "iter" to iterations, "salt" to b64.encodeToString(salt), "iv" to b64.encodeToString(iv),
            "cipher" to "aes-256-gcm", "ct" to b64.encodeToString(c.doFinal(plain)))
    }

    fun decrypt(pass: String, m: Map<*, *>): ByteArray? = runCatching {
        val b64 = Base64.getDecoder()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(pass, b64.decode(m["salt"] as String), (m["iter"] as Number).toInt()), GCMParameterSpec(128, b64.decode(m["iv"] as String)))
        c.doFinal(b64.decode(m["ct"] as String))
    }.getOrNull()

    private fun key(pass: String, salt: ByteArray, iter: Int) =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pass.toCharArray(), salt, iter, 256)).encoded, "AES")
}
