package com.clusternav.android.vault

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.clusternav.android.persistence.SafeFileIO
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface VaultKeyStore {
    suspend fun key(reason: String): ByteArray
    suspend fun exists(): Boolean
    suspend fun delete()
    suspend fun rebind(reason: String)
    suspend fun takeBiometricRebindOffer(): Boolean = false
}

class MemoryVaultKeyStore(
    private var stored: ByteArray? = null
) : VaultKeyStore {
    var failKeyLost = false
    var rebindOffered = false
    var authCalls = 0
    var deleted = false

    override suspend fun key(reason: String): ByteArray {
        authCalls += 1
        if (failKeyLost) throw VaultException(VaultError.KEY_LOST)
        val existing = stored
        if (existing != null) return existing.copyOf()
        val created = ByteArray(32).also { SecureRandom().nextBytes(it) }
        stored = created
        return created.copyOf()
    }

    override suspend fun exists(): Boolean = !failKeyLost && stored != null

    override suspend fun delete() {
        stored = null
        deleted = true
    }

    override suspend fun rebind(reason: String) {
        if (stored == null) throw VaultException(VaultError.KEY_LOST)
    }

    override suspend fun takeBiometricRebindOffer(): Boolean {
        val offered = rebindOffered
        rebindOffered = false
        return offered
    }
}

class AndroidVaultKeyStore(
    private val context: Context,
    folder: File,
    private val activityProvider: () -> FragmentActivity?
) : VaultKeyStore {
    private val wrappedKeyFile = File(folder, ".key.wrapped")
    private val folderDir = folder
    private var needsRebindOffer = false

    override suspend fun exists(): Boolean {
        if (!wrappedKeyFile.isFile) return false
        return runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            ks.containsAlias(KEY_ALIAS)
        }.getOrDefault(false)
    }

    override suspend fun key(reason: String): ByteArray {
        authenticate(reason)
        if (!wrappedKeyFile.isFile) {
            val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val wrapping = getOrCreateWrappingKey(forceNew = false)
            folderDir.mkdirs()
            val wrapped = wrap(fresh, wrapping)
            SafeFileIO.writeBytesAtomic(wrappedKeyFile, wrapped)
            return fresh
        }
        val wrapping = loadWrappingKey() ?: throw VaultException(VaultError.KEY_LOST)
        return try {
            unwrap(wrappedKeyFile.readBytes(), wrapping)
        } catch (_: KeyPermanentlyInvalidatedException) {
            needsRebindOffer = true
            throw VaultException(VaultError.KEY_LOST)
        } catch (_: Exception) {
            throw VaultException(VaultError.KEY_LOST)
        }
    }

    override suspend fun rebind(reason: String) {
        val existing = key(reason)
        try {
            val wrapping = getOrCreateWrappingKey(forceNew = true)
            val wrapped = wrap(existing, wrapping)
            SafeFileIO.writeBytesAtomic(wrappedKeyFile, wrapped)
            needsRebindOffer = false
        } finally {
            existing.fill(0)
        }
    }

    override suspend fun delete() {
        try {
            if (wrappedKeyFile.exists()) wrappedKeyFile.delete()
        } catch (_: Exception) {
        }
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
        needsRebindOffer = false
    }

    override suspend fun takeBiometricRebindOffer(): Boolean {
        val flag = needsRebindOffer
        needsRebindOffer = false
        return flag
    }

    private suspend fun authenticate(reason: String) {
        val activity = activityProvider() ?: throw VaultException(VaultError.UNAVAILABLE)
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            @Suppress("DEPRECATION")
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }
        val manager = BiometricManager.from(context)
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            throw VaultException(VaultError.UNAVAILABLE)
        }
        suspendCancellableCoroutine<Unit> { cont ->
            val executor = ContextCompat.getMainExecutor(activity)
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (cont.isActive) cont.resumeWithException(VaultException(VaultError.LOCKED, errString.toString()))
                    }
                }
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock documents")
                .setSubtitle(reason)
                .setAllowedAuthenticators(authenticators)
                .build()
            prompt.authenticate(info)
        }
    }

    private fun loadWrappingKey(): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return ks.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateWrappingKey(forceNew: Boolean): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (forceNew && ks.containsAlias(KEY_ALIAS)) {
            ks.deleteEntry(KEY_ALIAS)
        } else if (ks.containsAlias(KEY_ALIAS)) {
            (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(
                10,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(10)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    private fun wrap(plain: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return iv + ct
    }

    private fun unwrap(combined: ByteArray, key: SecretKey): ByteArray {
        if (combined.size <= 28) throw VaultException(VaultError.KEY_LOST)
        val iv = combined.copyOfRange(0, 12)
        val ct = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "clusternav.vault.wrap"
    }
}
