package com.clusternav.android.persistence

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.destinations.RidePlanList
import com.clusternav.core.destinations.SavedPlaces
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.history.RideHistoryPolicy
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

internal object AtomicJsonStore {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun write(target: File, content: String) {
        SafeFileIO.writeTextAtomic(target, content)
    }

    fun readTextOrNull(file: File): String? = SafeFileIO.readTextAtomic(file)
}

class SavedPlacesStore(storageDir: File) {
    private val placesFile = File(storageDir, "saved-places.json")
    private val favouritesFile = File(storageDir, "favourites.json")

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _places = MutableStateFlow(loadPlaces())
    val places: StateFlow<SavedPlaces> = _places.asStateFlow()

    private val _favourites = MutableStateFlow(loadFavourites())
    val favourites: StateFlow<FavouritesList> = _favourites.asStateFlow()

    var onChanged: (() -> Unit)? = null

    fun setHome(label: String, coordinate: Coordinate) {
        val next = _places.value.copy(home = Favourite(label = label.ifBlank { "Home" }, coordinate = coordinate))
        _places.value = next
        savePlaces(next)
        onChanged?.invoke()
    }

    fun clearHome() {
        if (_places.value.home == null) return
        val next = _places.value.copy(home = null)
        _places.value = next
        savePlaces(next)
        onChanged?.invoke()
    }

    fun setWork(label: String, coordinate: Coordinate) {
        val next = _places.value.copy(work = Favourite(label = label.ifBlank { "Work" }, coordinate = coordinate))
        _places.value = next
        savePlaces(next)
        onChanged?.invoke()
    }

    fun clearWork() {
        if (_places.value.work == null) return
        val next = _places.value.copy(work = null)
        _places.value = next
        savePlaces(next)
        onChanged?.invoke()
    }

    fun recordRecent(label: String, coordinate: Coordinate, enabled: Boolean) {
        if (!enabled) return
        val next = _places.value.recordingRecent(label, coordinate)
        _places.value = next
        savePlaces(next)
    }

    fun clearRecents() {
        val next = _places.value.clearingRecents()
        _places.value = next
        savePlaces(next)
    }

    fun addFavourite(label: String, coordinate: Coordinate) {
        val (next, _) = _favourites.value.add(label, coordinate)
        _favourites.value = next
        saveFavourites(next)
    }

    fun renameFavourite(id: String, to: String) {
        val next = _favourites.value.rename(id, to)
        _favourites.value = next
        saveFavourites(next)
    }

    fun removeFavourite(id: String) {
        val next = _favourites.value.delete(id)
        _favourites.value = next
        saveFavourites(next)
    }

    fun deleteFavouriteAt(coordinate: Coordinate) {
        val next = _favourites.value.deleteAt(coordinate)
        _favourites.value = next
        saveFavourites(next)
    }

    private fun loadPlaces(): SavedPlaces = try {
        AtomicJsonStore.readTextOrNull(placesFile)?.let {
            AtomicJsonStore.json.decodeFromString(SavedPlaces.serializer(), it)
        } ?: SavedPlaces()
    } catch (_: Exception) {
        _problem.value = "Couldn't read saved places."
        SavedPlaces()
    }

    private fun savePlaces(value: SavedPlaces) {
        try {
            AtomicJsonStore.write(placesFile, AtomicJsonStore.json.encodeToString(SavedPlaces.serializer(), value))
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save places on this phone."
        }
    }

    private fun loadFavourites(): FavouritesList = try {
        AtomicJsonStore.readTextOrNull(favouritesFile)?.let {
            AtomicJsonStore.json.decodeFromString(FavouritesList.serializer(), it)
        } ?: FavouritesList()
    } catch (_: Exception) {
        _problem.value = "Couldn't read saved favourites."
        FavouritesList()
    }

    private fun saveFavourites(value: FavouritesList) {
        try {
            AtomicJsonStore.write(favouritesFile, AtomicJsonStore.json.encodeToString(FavouritesList.serializer(), value))
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save favourites on this phone."
        }
    }
}

class RidePlanStore(storageDir: File) {
    private val file = File(storageDir, "ride-plans.json")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _plans = MutableStateFlow(load())
    val plans: StateFlow<RidePlanList> = _plans.asStateFlow()

    fun save(plan: RidePlan): Boolean {
        val (next, ok) = _plans.value.save(plan)
        if (!ok) return false
        _plans.value = next
        persist(next)
        return true
    }

    fun addImported(plan: RidePlan): String? {
        val (next, name) = _plans.value.add(plan)
        if (name == null) return null
        _plans.value = next
        persist(next)
        return name
    }

    fun remove(id: String) {
        val next = _plans.value.remove(id)
        _plans.value = next
        persist(next)
    }

    private fun load(): RidePlanList = AtomicJsonStore.readTextOrNull(file)?.let {
        try {
            AtomicJsonStore.json.decodeFromString(RidePlanList.serializer(), it)
        } catch (_: Exception) {
            null
        }
    } ?: RidePlanList()

    private fun persist(value: RidePlanList) {
        try {
            AtomicJsonStore.write(file, AtomicJsonStore.json.encodeToString(RidePlanList.serializer(), value))
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save ride plans on this phone."
        }
    }
}

@Serializable
data class SavedRoute(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val points: List<Coordinate>,
    val gaps: List<Int> = emptyList(),
    val waypoints: List<RouteWaypoint> = emptyList(),
    val distanceMetres: Double,
    val createdAtMs: Long
)

class RouteLibrary(storageDir: File) {
    private val file = File(storageDir, "saved-routes.json")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _routes = MutableStateFlow(load())
    val routes: StateFlow<List<SavedRoute>> = _routes.asStateFlow()

    fun add(route: SavedRoute) {
        val next = (listOf(route) + _routes.value.filterNot { it.id == route.id }).take(50)
        _routes.value = next
        persist(next)
    }

    fun remove(id: String) {
        val next = _routes.value.filterNot { it.id == id }
        _routes.value = next
        persist(next)
    }

    private fun load(): List<SavedRoute> = AtomicJsonStore.readTextOrNull(file)?.let {
        try {
            AtomicJsonStore.json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()), it)
        } catch (_: Exception) {
            null
        }
    } ?: emptyList()

    private fun persist(value: List<SavedRoute>) {
        try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()),
                    value
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save routes on this phone."
        }
    }
}

class RideHistoryStore(storageDir: File) {
    private val activeFile = File(storageDir, "ride-history.json")
    private val archiveFile = File(storageDir, "ride-archive.json")

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _rides = MutableStateFlow(load(activeFile))
    val rides: StateFlow<List<RideSummary>> = _rides.asStateFlow()

    private val _archived = MutableStateFlow(load(archiveFile))
    val archived: StateFlow<List<RideSummary>> = _archived.asStateFlow()

    fun record(summary: RideSummary, nowMs: Long) {
        val next = RideHistoryPolicy.pruned(_rides.value + summary, nowMs)
        _rides.value = next
        persist(activeFile, next)
    }

    fun archive(id: RideId) {
        val item = _rides.value.firstOrNull { it.id == id } ?: return
        val nextActive = _rides.value.filterNot { it.id == id }
        val nextArchive = (listOf(item) + _archived.value.filterNot { it.id == id }).take(200)
        _rides.value = nextActive
        _archived.value = nextArchive
        persist(activeFile, nextActive)
        persist(archiveFile, nextArchive)
    }

    fun delete(id: RideId) {
        val nextActive = _rides.value.filterNot { it.id == id }
        val nextArchive = _archived.value.filterNot { it.id == id }
        _rides.value = nextActive
        _archived.value = nextArchive
        persist(activeFile, nextActive)
        persist(archiveFile, nextArchive)
    }

    fun forgetDestinationNames() {
        fun scrub(list: List<RideSummary>): Pair<List<RideSummary>, Boolean> {
            var changed = false
            val out = list.map { ride ->
                val cleanTitle = if (ride.about?.isFree == true) "Free ride" else "Ride"
                val cleanAbout = ride.about?.copy(title = null)
                if (ride.title != cleanTitle || ride.about?.title != null) {
                    changed = true
                    ride.copy(title = cleanTitle, about = cleanAbout)
                } else {
                    ride
                }
            }
            return out to changed
        }
        val (nextActive, activeChanged) = scrub(_rides.value)
        if (activeChanged) {
            _rides.value = nextActive
            persist(activeFile, nextActive)
        }
        val (nextArchive, archiveChanged) = scrub(_archived.value)
        if (archiveChanged) {
            _archived.value = nextArchive
            persist(archiveFile, nextArchive)
        }
    }

    fun clearAll() {
        _rides.value = emptyList()
        _archived.value = emptyList()
        activeFile.delete()
        archiveFile.delete()
    }

    private fun load(file: File): List<RideSummary> = AtomicJsonStore.readTextOrNull(file)?.let {
        try {
            AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(RideSummary.serializer()),
                it
            )
        } catch (_: Exception) {
            null
        }
    } ?: emptyList()

    private fun persist(file: File, value: List<RideSummary>) {
        try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(RideSummary.serializer()),
                    value
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save ride history on this phone."
        }
    }
}

class RideTrackStore(storageDir: File) {
    private val dir = File(storageDir, "tracks")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    fun save(track: RideTrack) {
        if (track.points.isEmpty()) return
        val capped = track.copy(points = track.points.takeLast(RideTrack.MAX_POINTS_PER_TRACK))
        dir.mkdirs()
        try {
            AtomicJsonStore.write(
                File(dir, "${track.rideId.raw}.json"),
                AtomicJsonStore.json.encodeToString(RideTrack.serializer(), capped)
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save GPS track on this phone."
        }
        pruneOld()
    }

    fun load(rideId: RideId): RideTrack? {
        val file = File(dir, "${rideId.raw}.json")
        return AtomicJsonStore.readTextOrNull(file)?.let {
            try {
                AtomicJsonStore.json.decodeFromString(RideTrack.serializer(), it)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun delete(rideId: RideId) {
        File(dir, "${rideId.raw}.json").delete()
    }

    fun clearAll() {
        dir.deleteRecursively()
    }

    private fun pruneOld() {
        val files = dir.listFiles()?.filter { it.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        files.drop(RideTrack.MAX_TRACKS).forEach { it.delete() }
    }
}

@Serializable
data class ParkedBikeLocation(
    val coordinate: Coordinate,
    val savedAtMs: Long,
    val label: String = "Parked bike",
    val automatic: Boolean = true,
    val connectedSince: Boolean = false,
    val accuracyMetres: Double? = null
)

class ParkedBikeStore(storageDir: File) {
    private val file = File(storageDir, "parked-bike.json")
    private val _parked = MutableStateFlow(load())
    val parked: StateFlow<ParkedBikeLocation?> = _parked.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    var onChange: (() -> Unit)? = null

    var waitingForStop: Boolean = false
        private set

    fun save(sample: LocationSample, manual: Boolean) {
        val current = _parked.value
        if (!manual &&
            current != null &&
            !current.automatic &&
            !current.connectedSince &&
            current.coordinate.distanceTo(sample.coordinate) < SAME_STOP_METRES
        ) {
            return
        }
        waitingForStop = false
        saveInternal(
            ParkedBikeLocation(
                coordinate = sample.coordinate,
                savedAtMs = sample.timestampMs,
                label = "Parked bike",
                automatic = !manual,
                connectedSince = false,
                accuracyMetres = sample.horizontalAccuracy.takeIf { it.isFinite() && it >= 0.0 }
            )
        )
    }

    fun bikeConnected() {
        val current = _parked.value ?: return
        if (current.connectedSince) return
        saveInternal(current.copy(connectedSince = true))
    }

    fun missed(manual: Boolean, needsBackground: Boolean = false) {
        _problem.value = when {
            manual -> "Couldn't get your position. Try again under open sky."
            needsBackground -> "The bike disconnected while the phone was locked, when Android gives this app no background location."
            else -> "Couldn't get your position when the bike disconnected."
        }
    }

    fun markDisconnect(lastSpeedMps: Double?, coordinate: Coordinate?, nowMs: Long) {
        if (lastSpeedMps != null && lastSpeedMps > 3.0) {
            waitingForStop = true
            return
        }
        waitingForStop = false
        if (coordinate != null) {
            saveInternal(ParkedBikeLocation(coordinate, nowMs, automatic = true))
        }
    }

    fun onStoppedIfWaiting(coordinate: Coordinate, nowMs: Long) {
        if (!waitingForStop) return
        waitingForStop = false
        saveInternal(ParkedBikeLocation(coordinate, nowMs, automatic = true))
    }

    fun saveManual(coordinate: Coordinate, nowMs: Long, note: String = "Parked bike") {
        waitingForStop = false
        saveInternal(ParkedBikeLocation(coordinate, nowMs, note.ifBlank { "Parked bike" }, automatic = false))
    }

    fun clear() {
        waitingForStop = false
        _parked.value = null
        _problem.value = null
        file.delete()
        onChange?.invoke()
    }

    private fun saveInternal(value: ParkedBikeLocation) {
        _parked.value = value
        _problem.value = null
        try {
            AtomicJsonStore.write(file, AtomicJsonStore.json.encodeToString(ParkedBikeLocation.serializer(), value))
        } catch (_: Exception) {
            _problem.value = "Couldn't save the parked spot on this phone."
        }
        onChange?.invoke()
    }

    private fun load(): ParkedBikeLocation? = AtomicJsonStore.readTextOrNull(file)?.let {
        try {
            AtomicJsonStore.json.decodeFromString(ParkedBikeLocation.serializer(), it)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val SAME_STOP_METRES = 150.0
    }
}

@Serializable
enum class IncomingStatus {
    PENDING,
    RESERVED,
    ACCEPTED,
    FAILED
}

@Serializable
data class IncomingItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val receivedAtMs: Long,
    val coordinate: Coordinate? = null,
    val label: String? = null,
    val provenance: DestinationProvenance = DestinationProvenance.SHARED,
    val link: String? = null,
    val status: IncomingStatus = IncomingStatus.PENDING,
    val failureReason: String? = null
) {
    val isResolved: Boolean get() = coordinate != null
}

class IncomingInbox(storageDir: File) {
    private val file = File(storageDir, "incoming-inbox.json")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<IncomingItem>> = _items.asStateFlow()

    val waiting: List<IncomingItem>
        get() = _items.value.filter { it.status != IncomingStatus.RESERVED }

    fun add(item: IncomingItem, nowMs: Long): IncomingItem {
        val cleanedLabel = item.label?.trim()?.take(60)
        val existing = _items.value.firstOrNull {
            it.coordinate == item.coordinate && it.link == item.link && it.label == cleanedLabel
        }
        if (existing != null) {
            val refreshed = existing.copy(
                receivedAtMs = nowMs,
                status = if (existing.status == IncomingStatus.FAILED) IncomingStatus.PENDING else existing.status,
                failureReason = null
            )
            val next = (listOf(refreshed) + _items.value.filterNot { it.id == existing.id })
                .filter { nowMs - it.receivedAtMs < MAX_AGE_MS }
                .take(MAX_ITEMS)
            _items.value = next
            persist(next)
            return refreshed
        }
        val stored = item.copy(label = cleanedLabel)
        val next = (listOf(stored) + _items.value)
            .filter { nowMs - it.receivedAtMs < MAX_AGE_MS }
            .take(MAX_ITEMS)
        _items.value = next
        persist(next)
        return stored
    }

    fun resolve(id: String, coordinate: Coordinate, label: String?) {
        val target = _items.value.firstOrNull { it.id == id } ?: return
        val resolvedLabel = target.label?.takeIf { it.isNotBlank() } ?: label?.trim()?.take(60)
        val updated = target.copy(
            coordinate = coordinate,
            link = null,
            label = resolvedLabel,
            status = IncomingStatus.PENDING,
            failureReason = null
        )
        val next = _items.value.mapNotNull { item ->
            when {
                item.id == id -> updated
                item.status == IncomingStatus.PENDING &&
                    item.coordinate == coordinate &&
                    item.label == resolvedLabel -> null
                else -> item
            }
        }
        _items.value = next
        persist(next)
    }

    fun setStatus(id: String, status: IncomingStatus, failureReason: String? = null) {
        val next = _items.value.map { item ->
            if (item.id == id) item.copy(status = status, failureReason = failureReason) else item
        }
        _items.value = next
        persist(next)
    }

    fun consume(id: String) = remove(id)

    fun remove(id: String) {
        val next = _items.value.filterNot { it.id == id }
        _items.value = next
        persist(next)
    }

    fun prune(nowMs: Long) {
        val next = _items.value.filter { nowMs - it.receivedAtMs < MAX_AGE_MS }.take(MAX_ITEMS)
        if (next != _items.value) {
            _items.value = next
            persist(next)
        }
    }

    private fun load(): List<IncomingItem> {
        val loaded = AtomicJsonStore.readTextOrNull(file)?.let {
            try {
                AtomicJsonStore.json.decodeFromString(
                    kotlinx.serialization.builtins.ListSerializer(IncomingItem.serializer()),
                    it
                )
            } catch (_: Exception) {
                null
            }
        } ?: emptyList()
        return loaded.map { if (it.status == IncomingStatus.RESERVED) it.copy(status = IncomingStatus.PENDING) else it }
    }

    private fun persist(value: List<IncomingItem>) {
        try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(IncomingItem.serializer()),
                    value
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save waiting places on this phone."
        }
    }

    companion object {
        const val MAX_ITEMS = 10
        const val MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L
    }
}

class HeldRoutes(storageDir: File) {
    private val file = File(storageDir, "held-routes.json")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<SavedRoute>> = _items.asStateFlow()

    fun hold(route: SavedRoute) {
        val next = (listOf(route) + _items.value).take(5)
        _items.value = next
        persist(next)
    }

    fun clear(id: String) {
        val next = _items.value.filterNot { it.id == id }
        _items.value = next
        persist(next)
    }

    fun clearAll() {
        _items.value = emptyList()
        if (file.exists()) file.delete()
    }

    private fun load(): List<SavedRoute> = AtomicJsonStore.readTextOrNull(file)?.let {
        try {
            AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()),
                it
            )
        } catch (_: Exception) {
            null
        }
    } ?: emptyList()

    private fun persist(value: List<SavedRoute>) {
        try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()),
                    value
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save active route for recovery."
        }
    }
}
