package com.clusternav.android.ble

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class HondaKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val inMemoryFallback = HashMap<String, ByteArray>()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    @Synchronized
    fun load(deviceId: String): ByteArray? {
        val name = keyName(deviceId)
        inMemoryFallback[name]?.let { return it.copyOf() }
        val encoded = prefs.getString(name, null) ?: return null
        val decrypted = runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= 12) return@runCatching null
            val iv = combined.copyOfRange(0, 12)
            val cipherText = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(cipherText)
        }.getOrElse {
            _problem.value = "Couldn't unlock the saved Honda key from Android Keystore."
            null
        }
        if (decrypted != null) {
            _problem.value = null
            return decrypted
        }
        return null
    }

    @Synchronized
    fun save(deviceId: String, key: ByteArray) {
        val name = keyName(deviceId)
        inMemoryFallback[name] = key.copyOf()
        val ok = encryptAndPersist(name, key) || runCatching {
            resetMasterKey()
            encryptAndPersist(name, key)
        }.getOrDefault(false)
        if (!ok) {
            prefs.edit(commit = true) { remove(name) }
        }
        _problem.value = if (ok) {
            null
        } else {
            "Couldn't store the Honda key permanently; kept in memory for this session."
        }
    }

    private fun encryptAndPersist(name: String, key: ByteArray): Boolean = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val encrypted = cipher.doFinal(key)
        val combined = cipher.iv + encrypted
        prefs.edit(commit = true) { putString(name, Base64.encodeToString(combined, Base64.NO_WRAP)) }
        true
    } catch (e: InvalidKeyException) {
        false
    } catch (e: UnrecoverableKeyException) {
        false
    } catch (e: KeyStoreException) {
        false
    } catch (_: Exception) {
        false
    }

    @Synchronized
    fun delete(deviceId: String) {
        val name = keyName(deviceId)
        inMemoryFallback.remove(name)
        prefs.edit { remove(name) }
        _problem.value = null
    }

    private fun keyName(deviceId: String): String = "honda_${deviceId.uppercase(Locale.ROOT)}"

    private fun resetMasterKey() {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(ALIAS)) {
            ks.deleteEntry(ALIAS)
        }
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        const val PREFS_NAME = "clusternav_keystore_keys"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "clusternav_honda_wrapper"
    }
}
