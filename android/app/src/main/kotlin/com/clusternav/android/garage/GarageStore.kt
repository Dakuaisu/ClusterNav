package com.clusternav.android.garage

import android.content.SharedPreferences
import androidx.core.content.edit
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.garage.FuelEntry
import com.clusternav.core.garage.GarageBike
import com.clusternav.core.garage.ServiceItem
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.history.RideAccumulator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class GarageStore(
    storageDir: File,
    private val prefs: SharedPreferences
) {
    @Serializable
    private data class Pending(
        val bikeId: String,
        val kilometres: Double
    )

    @Serializable
    private data class Contents(
        val bikes: List<GarageBike> = emptyList(),
        val selectedBikeId: String? = null,
        val pending: Pending? = null
    )

    @Serializable
    private data class Envelope(
        val schemaVersion: Int = SCHEMA_VERSION,
        val payload: Contents
    )

    private val file = File(storageDir, "garage.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var contents = Contents()
    private val _bikes = MutableStateFlow<List<GarageBike>>(emptyList())
    val bikes: StateFlow<List<GarageBike>> = _bikes.asStateFlow()

    private val _selectedBikeId = MutableStateFlow<String?>(null)
    val selectedBikeId: StateFlow<String?> = _selectedBikeId.asStateFlow()

    private val _isBlocked = MutableStateFlow(false)
    val isBlocked: StateFlow<Boolean> = _isBlocked.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private var recovering = false
    private var fileUnavailable = false
    private var accumulator = RideAccumulator()
    private var recordingBikeId: String? = null
    private var lastCheckpointMs: Long? = null

    var onChange: (() -> Unit)? = null

    val isDiscardable: Boolean get() = _isBlocked.value && !fileUnavailable && !recovering
    val selectedBike: GarageBike? get() = contents.bikes.firstOrNull { it.id == contents.selectedBikeId }

    init {
        open()
    }

    fun reopen() {
        if (_isBlocked.value) open() else retryPendingUnlinks()
    }

    fun estimatedOdometer(id: String): Double? {
        val bike = contents.bikes.firstOrNull { it.id == id } ?: return null
        val extra = if (recordingBikeId == id) accumulator.estimatedMetres / 1_000.0 else 0.0
        return bike.odometerKm + extra
    }

    fun dueCount(nowMs: Long): Int =
        contents.bikes.sumOf { bike ->
            val odo = estimatedOdometer(bike.id) ?: bike.odometerKm
            bike.serviceItems.count { it.status(odo, nowMs) != ServiceItem.Status.FINE }
        }

    private fun open() {
        if (!SafeFileIO.existsAtomic(file)) {
            contents = Contents()
            _isBlocked.value = false
            recovering = false
            fileUnavailable = false
            _problem.value = null
            publish()
            return
        }
        try {
            val bytes = SafeFileIO.readBytesAtomicLimited(file, MAX_BYTES) ?: run {
                blockUnreadable()
                return
            }
            val env = json.decodeFromString<Envelope>(bytes.toString(Charsets.UTF_8))
            if (env.schemaVersion != SCHEMA_VERSION || !isValid(env.payload)) {
                blockUnreadable()
                return
            }
            val loaded = env.payload
            contents = loaded
            _isBlocked.value = false
            recovering = false
            fileUnavailable = false
            _problem.value = null

            val unlinks = pendingDashboardUnlinks()
            val (afterUnlink, unlinked) = removeLinks(unlinks, contents)
            val hasRecovery = afterUnlink.pending != null
            var next = afterUnlink
            val pend = afterUnlink.pending
            if (pend != null) {
                val idx = next.bikes.indexOfFirst { it.id == pend.bikeId }
                if (idx >= 0) {
                    val updatedBikes = next.bikes.toMutableList()
                    updatedBikes[idx] = updatedBikes[idx].copy(odometerKm = updatedBikes[idx].odometerKm + pend.kilometres)
                    next = next.copy(bikes = updatedBikes, pending = null)
                } else {
                    next = next.copy(pending = null)
                }
            }
            contents = next
            if (unlinked || hasRecovery) {
                if (!save(clearing = unlinks)) {
                    contents = loaded
                    if (hasRecovery) {
                        _isBlocked.value = true
                        recovering = true
                    }
                }
            } else {
                clearPendingUnlinks(unlinks)
            }
            publish()
        } catch (_: SafeFileIO.FileTooLargeException) {
            blockUnreadable()
        } catch (_: java.io.IOException) {
            _isBlocked.value = true
            recovering = false
            fileUnavailable = true
            _problem.value = "Stored garage data is temporarily unavailable. Try again."
            publish()
        } catch (_: Exception) {
            blockUnreadable()
        }
    }

    private fun blockUnreadable() {
        _isBlocked.value = true
        recovering = false
        fileUnavailable = false
        _problem.value = "Stored garage data can't be read. Discard it to start again."
        publish()
    }

    private fun isValid(value: Contents): Boolean {
        if (value.bikes.size > MAX_BIKES) return false
        val ids = value.bikes.map { it.id }.toSet()
        if (ids.size != value.bikes.size) return false
        if (value.selectedBikeId != null && value.selectedBikeId !in ids) return false
        if (value.bikes.any { !isValidBike(it) }) return false
        val pend = value.pending ?: return true
        if (!pend.kilometres.isFinite() || pend.kilometres < 0.0) return false
        val target = value.bikes.firstOrNull { it.id == pend.bikeId } ?: return false
        return (target.odometerKm + pend.kilometres).isFinite()
    }

    private fun isValidBike(bike: GarageBike): Boolean {
        if (!bike.odometerKm.isFinite() || bike.odometerKm < 0.0) return false
        if (bike.fuelEntries.size > MAX_FUEL_ENTRIES || bike.serviceItems.size > MAX_SERVICE_ITEMS) return false
        var prev = 0.0
        for (entry in bike.fuelEntries) {
            if (!entry.odometerKm.isFinite() || entry.odometerKm < prev ||
                !entry.litres.isFinite() || entry.litres <= 0.0 ||
                !entry.cost.isFinite() || entry.cost < 0.0
            ) {
                return false
            }
            prev = entry.odometerKm
        }
        return bike.serviceItems.all { item ->
            val km = item.everyKm
            val days = item.everyDays
            item.lastDoneKm.isFinite() && item.lastDoneKm >= 0.0 &&
                (km == null || (km.isFinite() && km > 0.0)) &&
                (days == null || days > 0)
        }
    }

    private fun save(clearing: Set<String> = emptySet(), notifyChange: Boolean = true): Boolean = try {
        val encoded = json.encodeToString(Envelope(SCHEMA_VERSION, contents))
        if (encoded.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            _problem.value = "Couldn't save the garage. Try again."
            false
        } else {
            SafeFileIO.writeTextAtomic(file, encoded)
            clearPendingUnlinks(clearing)
            _problem.value = null
            publish()
            if (notifyChange) onChange?.invoke()
            true
        }
    } catch (_: Exception) {
        _problem.value = "Couldn't save the garage. Try again."
        false
    }

    private fun change(notifyChange: Boolean = true, update: (Contents) -> Contents?): Boolean {
        if (_isBlocked.value) return false
        val before = contents
        val unlinks = pendingDashboardUnlinks()
        val (cleaned, _) = removeLinks(unlinks, contents)
        val candidate = update(cleaned) ?: return false
        if (!isValid(candidate)) return false
        contents = candidate
        return if (save(clearing = unlinks, notifyChange = notifyChange)) {
            true
        } else {
            contents = before
            publish()
            false
        }
    }

    private fun publish() {
        _bikes.value = contents.bikes
        _selectedBikeId.value = contents.selectedBikeId
    }

    private fun pendingDashboardUnlinks(): Set<String> =
        prefs.getStringSet(PENDING_UNLINKS_KEY, emptySet())?.toSet().orEmpty()

    private fun storePendingUnlinks(ids: Set<String>) {
        prefs.edit {
            if (ids.isEmpty()) remove(PENDING_UNLINKS_KEY) else putStringSet(PENDING_UNLINKS_KEY, ids)
        }
    }

    private fun clearPendingUnlinks(ids: Set<String>) {
        if (ids.isEmpty()) return
        storePendingUnlinks(pendingDashboardUnlinks() - ids)
    }

    private fun removeLinks(ids: Set<String>, source: Contents): Pair<Contents, Boolean> {
        if (ids.isEmpty()) return source to false
        var changed = false
        val updated = source.bikes.map { bike ->
            if (bike.linkedBikeId != null && bike.linkedBikeId in ids) {
                changed = true
                bike.copy(linkedBikeId = null)
            } else {
                bike
            }
        }
        return if (changed) source.copy(bikes = updated) to true else source to false
    }

    private fun retryPendingUnlinks() {
        val unlinks = pendingDashboardUnlinks()
        if (unlinks.isEmpty()) return
        if (contents.bikes.none { it.linkedBikeId != null && it.linkedBikeId in unlinks }) {
            clearPendingUnlinks(unlinks)
            return
        }
        if (!flush()) return
        val remaining = pendingDashboardUnlinks()
        if (remaining.isEmpty()) return
        if (contents.bikes.any { it.linkedBikeId != null && it.linkedBikeId in remaining }) {
            change { it }
        } else {
            clearPendingUnlinks(remaining)
        }
    }

    fun addBike(bike: GarageBike): Boolean = change { c ->
        if (c.bikes.size >= MAX_BIKES || c.bikes.any { it.id == bike.id } || !isValidBike(bike)) return@change null
        c.copy(bikes = c.bikes + bike, selectedBikeId = c.selectedBikeId ?: bike.id)
    }

    fun renameBike(id: String, name: String): Boolean = change { c ->
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@change null
        val idx = c.bikes.indexOfFirst { it.id == id }
        if (idx < 0) return@change null
        val list = c.bikes.toMutableList().apply { this[idx] = this[idx].copy(name = trimmed) }
        c.copy(bikes = list)
    }

    fun removeBike(id: String): Boolean {
        if (!flush()) return false
        return change { c ->
            if (c.bikes.none { it.id == id }) return@change null
            val list = c.bikes.filterNot { it.id == id }
            val nextSelected = if (c.selectedBikeId == id) list.firstOrNull()?.id else c.selectedBikeId
            c.copy(bikes = list, selectedBikeId = nextSelected)
        }
    }

    fun selectBike(id: String): Boolean {
        if (!flush()) return false
        return change { c ->
            if (c.bikes.none { it.id == id }) return@change null
            c.copy(selectedBikeId = id)
        }
    }

    fun setOdometer(kilometres: Double, bikeId: String, nowMs: Long): Boolean {
        if (!kilometres.isFinite() || kilometres < 0.0 || !flush()) return false
        return change { c ->
            val idx = c.bikes.indexOfFirst { it.id == bikeId }
            if (idx < 0) return@change null
            val list = c.bikes.toMutableList().apply {
                this[idx] = this[idx].copy(odometerKm = kilometres, odometerSetAtMs = nowMs)
            }
            c.copy(bikes = list)
        }
    }

    fun addFuel(entry: FuelEntry, bikeId: String): Boolean {
        if (!flush()) return false
        return change { c ->
            val idx = c.bikes.indexOfFirst { it.id == bikeId }
            if (idx < 0 || c.bikes[idx].fuelEntries.size >= MAX_FUEL_ENTRIES) return@change null
            val bike = c.bikes[idx]
            val added = bike.addFuel(entry) ?: return@change null
            val updated = if (entry.odometerKm >= bike.odometerKm) {
                added.copy(odometerKm = entry.odometerKm, odometerSetAtMs = entry.dateMs)
            } else {
                added
            }
            c.copy(bikes = c.bikes.toMutableList().apply { this[idx] = updated })
        }
    }

    fun updateFuel(entry: FuelEntry, bikeId: String): Boolean {
        if (!flush()) return false
        return change { c ->
            val idx = c.bikes.indexOfFirst { it.id == bikeId }
            if (idx < 0) return@change null
            val updated = c.bikes[idx].updateFuel(entry) ?: return@change null
            c.copy(bikes = c.bikes.toMutableList().apply { this[idx] = updated })
        }
    }

    fun removeFuel(entryId: String, bikeId: String): Boolean = change { c ->
        val idx = c.bikes.indexOfFirst { it.id == bikeId }
        if (idx < 0) return@change null
        val updated = c.bikes[idx].removeFuel(entryId) ?: return@change null
        c.copy(bikes = c.bikes.toMutableList().apply { this[idx] = updated })
    }

    fun addService(item: ServiceItem, bikeId: String): Boolean = change { c ->
        val idx = c.bikes.indexOfFirst { it.id == bikeId }
        if (idx < 0 || c.bikes[idx].serviceItems.size >= MAX_SERVICE_ITEMS) return@change null
        val list = c.bikes.toMutableList().apply {
            this[idx] = this[idx].copy(serviceItems = this[idx].serviceItems + item)
        }
        c.copy(bikes = list)
    }

    fun removeService(serviceId: String, bikeId: String): Boolean = change { c ->
        val idx = c.bikes.indexOfFirst { it.id == bikeId }
        if (idx < 0 || c.bikes[idx].serviceItems.none { it.id == serviceId }) return@change null
        val list = c.bikes.toMutableList().apply {
            this[idx] = this[idx].copy(serviceItems = this[idx].serviceItems.filterNot { it.id == serviceId })
        }
        c.copy(bikes = list)
    }

    fun completeService(serviceId: String, bikeId: String, nowMs: Long): Boolean {
        if (!flush()) return false
        return change { c ->
            val bIdx = c.bikes.indexOfFirst { it.id == bikeId }
            if (bIdx < 0) return@change null
            val bike = c.bikes[bIdx]
            val sIdx = bike.serviceItems.indexOfFirst { it.id == serviceId }
            if (sIdx < 0) return@change null
            val items = bike.serviceItems.toMutableList().apply {
                this[sIdx] = this[sIdx].copy(lastDoneKm = bike.odometerKm, lastDoneAtMs = nowMs)
            }
            c.copy(bikes = c.bikes.toMutableList().apply { this[bIdx] = bike.copy(serviceItems = items) })
        }
    }

    fun setOilInterval(kilometres: Double, serviceId: String, bikeId: String): Boolean {
        if (!kilometres.isFinite() || kilometres !in 3_000.0..5_000.0) return false
        return change { c ->
            val bIdx = c.bikes.indexOfFirst { it.id == bikeId }
            if (bIdx < 0) return@change null
            val bike = c.bikes[bIdx]
            val sIdx = bike.serviceItems.indexOfFirst { it.id == serviceId }
            if (sIdx < 0 || bike.serviceItems[sIdx].kind != ServiceItem.Kind.EngineOil) return@change null
            val items = bike.serviceItems.toMutableList().apply {
                this[sIdx] = this[sIdx].copy(everyKm = kilometres)
            }
            c.copy(bikes = c.bikes.toMutableList().apply { this[bIdx] = bike.copy(serviceItems = items) })
        }
    }

    fun unlinkDashboard(dashboardId: String): Boolean {
        if (_isBlocked.value) return false
        if (contents.bikes.none { it.linkedBikeId == dashboardId }) return true
        if (!flush()) return false
        if (contents.bikes.none { it.linkedBikeId == dashboardId }) return true
        return change { c ->
            c.copy(bikes = c.bikes.map { if (it.linkedBikeId == dashboardId) it.copy(linkedBikeId = null) else it })
        }
    }

    fun forgetDashboard(dashboardId: String) {
        if (unlinkDashboard(dashboardId)) return
        val pending = pendingDashboardUnlinks()
        if (dashboardId !in pending) {
            storePendingUnlinks(pending + dashboardId)
        }
    }

    fun add(fix: LocationFix, nowMs: Long, connectedBikeId: String? = null) {
        if (_isBlocked.value) return
        val id = connectedBikeId?.let { dash -> contents.bikes.firstOrNull { it.linkedBikeId == dash }?.id }
            ?: contents.selectedBikeId
        if (recordingBikeId != id && !flush()) return
        if (id == null) return
        if (recordingBikeId == null) {
            recordingBikeId = id
            lastCheckpointMs = nowMs
        }
        accumulator.add(fix)
        val lastCp = lastCheckpointMs
        if (lastCp != null && nowMs - lastCp >= CHECKPOINT_INTERVAL_MS) {
            val pend = Pending(bikeId = id, kilometres = accumulator.estimatedMetres / 1_000.0)
            if (change(notifyChange = false) { it.copy(pending = pend) }) {
                lastCheckpointMs = nowMs
            }
        }
    }

    fun flush(): Boolean {
        if (_isBlocked.value) return false
        val id = recordingBikeId ?: return true
        val kilometres = accumulator.estimatedMetres / 1_000.0
        if (kilometres > 0.0 || contents.pending != null) {
            val saved = change { c ->
                val idx = c.bikes.indexOfFirst { it.id == id }
                if (idx < 0) return@change null
                val list = c.bikes.toMutableList().apply {
                    this[idx] = this[idx].copy(odometerKm = this[idx].odometerKm + kilometres)
                }
                c.copy(bikes = list, pending = null)
            }
            if (!saved) return false
        }
        accumulator = RideAccumulator()
        recordingBikeId = null
        lastCheckpointMs = null
        return true
    }

    fun discardStored() {
        try {
            if (SafeFileIO.existsAtomic(file) && !SafeFileIO.deleteAtomic(file)) {
                _problem.value = "Couldn't remove the stored garage."
                return
            }
            contents = Contents()
            accumulator = RideAccumulator()
            recordingBikeId = null
            lastCheckpointMs = null
            _isBlocked.value = false
            recovering = false
            fileUnavailable = false
            _problem.value = null
            clearPendingUnlinks(pendingDashboardUnlinks())
            publish()
            onChange?.invoke()
        } catch (_: Exception) {
            _problem.value = "Couldn't remove the stored garage."
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_BYTES = 512 * 1_024
        const val MAX_BIKES = 8
        const val MAX_FUEL_ENTRIES = 500
        const val MAX_SERVICE_ITEMS = 20
        const val CHECKPOINT_INTERVAL_MS = 60_000L
        const val PENDING_UNLINKS_KEY = "garagePendingDashboardUnlinks"
    }
}
