package com.clusternav.android.safety

import com.clusternav.android.persistence.SafeFileIO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class CrashEmergencyDetails(
    val emergencyNumber: String = "112",
    val contactNumber: String = "",
    val medicalLine: String = "",
    val showMedicalOnLockScreen: Boolean = false
)

@Serializable
private data class CrashEmergencyEnvelope(
    val schemaVersion: Int = 1,
    val payload: CrashEmergencyDetails
)

class CrashEmergencyStore(storageDir: File) {
    private val file = File(storageDir, "crash-emergency.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _details = MutableStateFlow(CrashEmergencyDetails())
    val details: StateFlow<CrashEmergencyDetails> = _details.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    var isBlocked: Boolean = false
        private set

    init {
        load()
    }

    private fun load() {
        if (!SafeFileIO.existsAtomic(file)) return
        try {
            val bytes = SafeFileIO.readBytesAtomicLimited(file, MAX_BYTES) ?: return
            val env = json.decodeFromString<CrashEmergencyEnvelope>(bytes.toString(Charsets.UTF_8))
            if (env.schemaVersion != SCHEMA_VERSION) {
                isBlocked = true
                _problem.value = "Emergency details can't be read. They have not been overwritten."
                return
            }
            _details.value = env.payload
            isBlocked = false
            _problem.value = null
        } catch (_: Exception) {
            isBlocked = true
            _problem.value = "Emergency details can't be read. They have not been overwritten."
        }
    }

    fun save(value: CrashEmergencyDetails): Boolean {
        val emergency = normalizeNumber(value.emergencyNumber, allowsEmpty = false)
        val contact = normalizeNumber(value.contactNumber, allowsEmpty = true)
        if (emergency == null || contact == null || value.medicalLine.length > MAX_MEDICAL_LENGTH) {
            _problem.value = "Use phone numbers and a medical line of at most 140 characters."
            return false
        }
        val cleaned = value.copy(
            emergencyNumber = emergency,
            contactNumber = contact,
            medicalLine = value.medicalLine.trim()
        )
        return try {
            val encoded = json.encodeToString(CrashEmergencyEnvelope(SCHEMA_VERSION, cleaned))
            if (encoded.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
                _problem.value = "Emergency details couldn't be saved. Existing data was kept."
                return false
            }
            SafeFileIO.writeTextAtomic(file, encoded)
            _details.value = cleaned
            isBlocked = false
            _problem.value = null
            true
        } catch (_: Exception) {
            _problem.value = "Emergency details couldn't be saved. Existing data was kept."
            false
        }
    }

    fun clear(): Boolean = try {
        if (SafeFileIO.existsAtomic(file) && !SafeFileIO.deleteAtomic(file)) {
            _problem.value = "Emergency details couldn't be removed."
            return false
        }
        _details.value = CrashEmergencyDetails()
        isBlocked = false
        _problem.value = null
        true
    } catch (_: Exception) {
        _problem.value = "Emergency details couldn't be removed."
        false
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_BYTES = 10_000
        const val MAX_MEDICAL_LENGTH = 140

        internal fun normalizeNumber(text: String, allowsEmpty: Boolean): String? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return if (allowsEmpty) "" else null
            val out = StringBuilder()
            for (ch in trimmed) {
                when {
                    ch in '0'..'9' -> out.append(ch)
                    ch == '+' && out.isEmpty() -> out.append('+')
                    ch in " ()-." -> continue
                    else -> return null
                }
            }
            val digits = out.count { it != '+' }
            return if (digits in 2..20) out.toString() else null
        }
    }
}
