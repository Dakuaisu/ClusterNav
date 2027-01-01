package com.clusternav.android.vault

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.clusternav.android.persistence.SafeFileIO
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.util.UUID
import javax.crypto.AEADBadTagException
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
    private val activityProvider: () -> FragmentActivity?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : VaultKeyStore {
    private val wrappedKeyFile = File(folder, ".key.wrapped")
    private val folderDir = folder
    @Volatile
    private var needsRebindOffer = false
    internal var wrappingKeyLoader: ((String) -> SecretKey?)? = null

    private data class WrappedPayload(val alias: String, val cipherBytes: ByteArray)

    private fun parsePayload(raw: ByteArray): WrappedPayload {
        if (raw.size > 4 && raw[0] == 'v'.code.toByte() && raw[1] == '2'.code.toByte() && raw[2] == ':'.code.toByte()) {
            val nl = raw.indexOf('\n'.code.toByte())
            if (nl in 4 until raw.size - 1) {
                val alias = raw.copyOfRange(3, nl).toString(Charsets.UTF_8)
                if (alias.startsWith(ALIAS_PREFIX)) {
                    return WrappedPayload(alias, raw.copyOfRange(nl + 1, raw.size))
                }
            }
        }
        return WrappedPayload(KEY_ALIAS, raw)
    }

    private fun encodePayload(alias: String, cipherBytes: ByteArray): ByteArray {
        val header = "v2:$alias\n".toByteArray(Charsets.UTF_8)
        return header + cipherBytes
    }

    override suspend fun exists(): Boolean = withContext(ioDispatcher) {
        val raw = try {
            SafeFileIO.readBytesAtomic(wrappedKeyFile)
        } catch (_: IOException) {
            throw VaultException(VaultError.UNAVAILABLE)
        } ?: return@withContext false
        val payload = parsePayload(raw)
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            ks.containsAlias(payload.alias)
        } catch (_: Exception) {
            throw VaultException(VaultError.UNAVAILABLE)
        }
    }

    override suspend fun key(reason: String): ByteArray {
        authenticate(reason)
        return withContext(ioDispatcher) {
            val raw = try {
                SafeFileIO.readBytesAtomic(wrappedKeyFile)
            } catch (_: IOException) {
                throw VaultException(VaultError.UNAVAILABLE)
            }
            if (raw == null) {
                val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
                try {
                    val alias = KEY_ALIAS
                    val wrapping = getOrCreateWrappingKey(alias, forceNew = false)
                    folderDir.mkdirs()
                    val wrapped = wrap(fresh, wrapping)
                    SafeFileIO.writeBytesAtomic(wrappedKeyFile, encodePayload(alias, wrapped))
                    return@withContext fresh
                } catch (e: Throwable) {
                    fresh.fill(0)
                    throw e
                }
            }
            return@withContext unwrapExistingKey(raw)
        }
    }

    internal fun unwrapExistingKey(raw: ByteArray): ByteArray {
        val payload = parsePayload(raw)
        return try {
            val wrapping = (wrappingKeyLoader?.invoke(payload.alias) ?: loadWrappingKey(payload.alias))
                ?: throw VaultException(VaultError.KEY_LOST)
            unwrap(payload.cipherBytes, wrapping)
        } catch (e: VaultException) {
            throw e
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw VaultException(VaultError.KEY_LOST)
        } catch (_: UnrecoverableKeyException) {
            throw VaultException(VaultError.KEY_LOST)
        } catch (_: AEADBadTagException) {
            throw VaultException(VaultError.KEY_LOST)
        } catch (_: UserNotAuthenticatedException) {
            throw VaultException(VaultError.LOCKED)
        } catch (_: IOException) {
            throw VaultException(VaultError.UNAVAILABLE)
        } catch (_: Exception) {
            throw VaultException(VaultError.UNAVAILABLE)
        }
    }

    override suspend fun rebind(reason: String) {
        val raw = withContext(ioDispatcher) {
            try {
                SafeFileIO.readBytesAtomic(wrappedKeyFile)
            } catch (_: IOException) {
                throw VaultException(VaultError.UNAVAILABLE)
            }
        }
        val oldAlias = raw?.let { parsePayload(it).alias } ?: KEY_ALIAS
        val existing = key(reason)
        val newAlias = "${ALIAS_PREFIX}.${UUID.randomUUID()}"
        try {
            withContext(ioDispatcher) {
                val wrapping = getOrCreateWrappingKey(newAlias, forceNew = true)
                val wrapped = wrap(existing, wrapping)
                SafeFileIO.writeBytesAtomic(wrappedKeyFile, encodePayload(newAlias, wrapped))
                try {
                    val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                    if (oldAlias != newAlias && ks.containsAlias(oldAlias)) {
                        ks.deleteEntry(oldAlias)
                    }
                } catch (_: Exception) {
                }
            }
            needsRebindOffer = false
        } finally {
            existing.fill(0)
        }
    }

    override suspend fun delete() = withContext(ioDispatcher) {
        val oldAlias = try {
            SafeFileIO.readBytesAtomic(wrappedKeyFile)?.let { parsePayload(it).alias }
        } catch (_: Exception) {
            null
        }
        val deleted = SafeFileIO.deleteAtomic(wrappedKeyFile)
        if (!deleted && wrappedKeyFile.exists()) {
            throw VaultException(VaultError.UNAVAILABLE)
        }
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (oldAlias != null && ks.containsAlias(oldAlias)) ks.deleteEntry(oldAlias)
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val a = aliases.nextElement()
                if (a.startsWith(ALIAS_PREFIX)) ks.deleteEntry(a)
            }
        } catch (_: Exception) {
            throw VaultException(VaultError.UNAVAILABLE)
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
        val manager = BiometricManager.from(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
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
                cont.invokeOnCancellation { prompt.cancelAuthentication() }
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Unlock documents")
                    .setSubtitle(reason)
                    .setAllowedAuthenticators(authenticators)
                    .build()
                prompt.authenticate(info)
            }
            return
        }

        // biometric-1.4.0 rejects combining BIOMETRIC_STRONG with DEVICE_CREDENTIAL (and DEVICE_CREDENTIAL alone) on API 29.
        val canBiometric = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
        if (!canBiometric) {
            confirmDeviceCredentialApi29(activity, reason)
            return
        }
        val fallbackToCredential = suspendCancellableCoroutine<Boolean> { cont ->
            val executor = ContextCompat.getMainExecutor(activity)
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (cont.isActive) cont.resume(false)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (!cont.isActive) return
                        if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                            errorCode == BiometricPrompt.ERROR_LOCKOUT ||
                            errorCode == BiometricPrompt.ERROR_LOCKOUT_PERMANENT
                        ) {
                            cont.resume(true)
                        } else {
                            cont.resumeWithException(VaultException(VaultError.LOCKED, errString.toString()))
                        }
                    }
                }
            )
            cont.invokeOnCancellation { prompt.cancelAuthentication() }
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock documents")
                .setSubtitle(reason)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButtonText("Use screen lock")
                .build()
            prompt.authenticate(info)
        }
        if (fallbackToCredential) {
            confirmDeviceCredentialApi29(activity, reason)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun confirmDeviceCredentialApi29(activity: FragmentActivity, reason: String) {
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: throw VaultException(VaultError.UNAVAILABLE)
        val intent = keyguard.createConfirmDeviceCredentialIntent("Unlock documents", reason)
            ?: throw VaultException(VaultError.UNAVAILABLE)
        suspendCancellableCoroutine<Unit> { cont ->
            val key = "vault-cred-${UUID.randomUUID()}"
            var launcher: ActivityResultLauncher<android.content.Intent>? = null
            launcher = activity.activityResultRegistry.register(
                key,
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                launcher?.unregister()
                launcher = null
                if (!cont.isActive) return@register
                if (result.resultCode == Activity.RESULT_OK) {
                    cont.resume(Unit)
                } else {
                    cont.resumeWithException(VaultException(VaultError.LOCKED, "Screen lock confirmation cancelled."))
                }
            }
            cont.invokeOnCancellation {
                launcher?.unregister()
                launcher = null
            }
            try {
                launcher?.launch(intent)
            } catch (e: Throwable) {
                launcher?.unregister()
                launcher = null
                if (cont.isActive) cont.resumeWithException(VaultException(VaultError.UNAVAILABLE, e.message ?: "Screen lock unavailable."))
            }
        }
    }

    private fun loadWrappingKey(alias: String): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return ks.getKey(alias, null) as? SecretKey
    }

    private fun getOrCreateWrappingKey(alias: String, forceNew: Boolean): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (forceNew && ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        } else if (ks.containsAlias(alias)) {
            (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(false)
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
        private const val ALIAS_PREFIX = "clusternav.vault.wrap"
        private const val KEY_ALIAS = ALIAS_PREFIX
    }
}
