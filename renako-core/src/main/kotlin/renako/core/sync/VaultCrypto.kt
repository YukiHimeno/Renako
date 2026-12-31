package renako.core.sync

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encryption (E2EE) helper for Renako remote sync (WebDAV / S3 / LocalFolder).
 *
 * Wire format when passphrase is set:
 *   [4 bytes magic "RNK1"] [12 bytes random IV] [ciphertext + 16 bytes AES-256-GCM auth tag]
 *
 * Uses PBKDF2WithHmacSHA256 (120,000 iterations) with a deterministic vault salt so any device
 * with the same passphrase derives the exact same AES-256 key. Works identically on JDK 21 & Android 8+.
 */
object VaultCrypto {
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'N'.code.toByte(), 'K'.code.toByte(), '1'.code.toByte())
    private val SALT = "renako-e2ee-v1-salt-2027".toByteArray(Charsets.UTF_8)
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private val rng = SecureRandom()

    @Volatile
    private var cachedPassphrase: String? = null
    @Volatile
    private var cachedKey: SecretKeySpec? = null

    private fun deriveKey(passphrase: String): SecretKeySpec {
        if (cachedPassphrase == passphrase) {
            cachedKey?.let { return it }
        }
        val spec = PBEKeySpec(passphrase.toCharArray(), SALT, 120_000, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = skf.generateSecret(spec).encoded
        val key = SecretKeySpec(keyBytes, "AES")
        cachedPassphrase = passphrase
        cachedKey = key
        return key
    }

    fun isEncrypted(bytes: ByteArray): Boolean =
        bytes.size > MAGIC.size + IV_BYTES + 16 &&
            bytes[0] == MAGIC[0] && bytes[1] == MAGIC[1] && bytes[2] == MAGIC[2] && bytes[3] == MAGIC[3]

    fun encrypt(plain: ByteArray, passphrase: String): ByteArray {
        if (passphrase.isBlank()) return plain
        val key = deriveKey(passphrase)
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plain)
        return ByteArray(MAGIC.size + IV_BYTES + cipherBytes.size).apply {
            System.arraycopy(MAGIC, 0, this, 0, MAGIC.size)
            System.arraycopy(iv, 0, this, MAGIC.size, IV_BYTES)
            System.arraycopy(cipherBytes, 0, this, MAGIC.size + IV_BYTES, cipherBytes.size)
        }
    }

    fun decrypt(data: ByteArray, passphrase: String): ByteArray {
        if (!isEncrypted(data)) return data
        require(passphrase.isNotBlank()) { "远端数据已启用端到端加密，请先在同步设置中填写加密口令" }
        val key = deriveKey(passphrase)
        val iv = data.copyOfRange(MAGIC.size, MAGIC.size + IV_BYTES)
        val cipherBytes = data.copyOfRange(MAGIC.size + IV_BYTES, data.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(cipherBytes)
    }
}
