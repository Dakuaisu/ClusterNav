package com.clusternav.android.vault

import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object VaultCrypto {
    enum class Purpose(val wire: String) {
        INDEX("index"),
        FILE("file")
    }

    const val INDEX_ID = "00000000-0000-0000-0000-000000000000"
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16
    const val OVERHEAD_BYTES = NONCE_BYTES + TAG_BYTES

    private val random = SecureRandom()

    fun seal(plain: ByteArray, key: ByteArray, id: String, purpose: Purpose): ByteArray {
        require(key.size == 32) { "Vault key must be 32 bytes" }
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        cipher.updateAAD(associatedData(id, purpose))
        val ctAndTag = cipher.doFinal(plain)
        return nonce + ctAndTag
    }

    fun open(combined: ByteArray, key: ByteArray, id: String, purpose: Purpose): ByteArray {
        if (key.size != 32 || combined.size < OVERHEAD_BYTES) {
            throw VaultException(VaultError.CORRUPT)
        }
        return try {
            val nonce = combined.copyOfRange(0, NONCE_BYTES)
            val ctAndTag = combined.copyOfRange(NONCE_BYTES, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
            cipher.updateAAD(associatedData(id, purpose))
            cipher.doFinal(ctAndTag)
        } catch (_: Exception) {
            throw VaultException(VaultError.CORRUPT)
        }
    }

    fun associatedData(id: String, purpose: Purpose): ByteArray =
        "clusternav vault v1|${id.lowercase(Locale.ROOT)}|${purpose.wire}".toByteArray(Charsets.UTF_8)
}
