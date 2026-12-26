package me.proctor.shieldplayer.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Secrets this device keeps for itself (its hub credentials, its own login pool): AES-256-GCM under a key in the
 * Android Keystore, so a copied preferences file is useless. If the Keystore isn't usable on a device, a random key
 * in no-backup storage is the fallback (still never in a backup and never in the preferences file).
 */
class LocalVault(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("vault", Context.MODE_PRIVATE)
    // 1.37 (second opinion #1): in preview the key lives in memory only. The Android Keystore isn't per-folder, so a
    // preview must never create or read its alias, and nothing preview seals needs to survive the process.
    private val key: SecretKey by lazy { if (me.proctor.shieldplayer.preview.Preview.active) memoryKey() else keystoreKey() ?: fileKey() }

    private fun memoryKey(): SecretKey = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")

    private fun keystoreKey(): SecretKey? = runCatching {
        if (me.proctor.shieldplayer.preview.Preview.active) throw IllegalStateException("preview") // never the Keystore (see [key])
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }.getOrNull()?.takeIf { k -> runCatching { seal(k, "probe".toByteArray()) }.isSuccess }

    private fun fileKey(): SecretKey {
        val f = File(ctx.noBackupFilesDir, "vault.key")
        if (!f.isFile) f.writeBytes(ByteArray(32).also { SecureRandom().nextBytes(it) })
        return SecretKeySpec(f.readBytes(), "AES")
    }

    private fun seal(k: SecretKey, plain: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, k)
        return "kv1." + Base64.getEncoder().encodeToString(c.iv + c.doFinal(plain))
    }

    fun put(name: String, value: String?) {
        if (value == null) { sp.edit().remove(name).apply(); return }
        sp.edit().putString(name, seal(key, value.toByteArray())).apply()
    }

    /** 1.48: [put], on flash before it returns, and read back: true only when [value] is safely here (its other copy can go). */
    fun putNow(name: String, value: String): Boolean = runCatching { sp.edit().putString(name, seal(key, value.toByteArray())).commit() && get(name) == value }.getOrDefault(false)

    fun get(name: String): String? = sp.getString(name, null)?.takeIf { it.startsWith("kv1.") }?.let { s ->
        runCatching {
            val raw = Base64.getDecoder().decode(s.removePrefix("kv1."))
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
            String(c.doFinal(raw, 12, raw.size - 12))
        }.getOrNull()
    }

    /** Moves a plain-text value out of [prefs] into the vault (one time, on upgrade). */
    fun migrate(prefs: android.content.SharedPreferences, from: String, to: String = from) {
        val plain = prefs.getString(from, null) ?: return
        if (get(to) == null) put(to, plain)
        prefs.edit().remove(from).apply()
    }

    companion object { const val ALIAS = "catseye_vault_v1" }
}
