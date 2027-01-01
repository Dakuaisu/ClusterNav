package com.clusternav.android.persistence

import androidx.core.content.edit
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.destinations.RidePlanList
import com.clusternav.core.destinations.SavedPlaces
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideAccumulator
import com.clusternav.core.history.RideHistoryArchive
import com.clusternav.core.history.RideHistoryPolicy
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.RideTrackMetadata
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.routing.BlockedRoad
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SavedRouteRef
import com.clusternav.android.navigation.FollowedRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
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

    private fun load(): RidePlanList = try {
        AtomicJsonStore.readTextOrNull(file)?.let {
            AtomicJsonStore.json.decodeFromString(RidePlanList.serializer(), it)
        }
    } catch (_: Exception) {
        null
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
    val points: List<Coordinate> = emptyList(),
    val gaps: List<Int> = emptyList(),
    val waypoints: List<RouteWaypoint> = emptyList(),
    val distanceMetres: Double,
    val createdAtMs: Long = 0L,
    val longestGapMetres: Double = 0.0,
    val recordedSeconds: Double? = null,
    val elevation: ElevationProfile? = null,
    val ends: List<Coordinate>? = null,
    val hasMiddle: Boolean? = null,
    val generated: Boolean? = null
) {
    val importedAtMs: Long get() = createdAtMs
    val canShareWithoutEnds: Boolean get() = hasMiddle ?: (distanceMetres >= 2_500.0)
}

class RouteLibrary(storageDir: File) {
    private val directory = File(storageDir, "routes")
    private val indexFile = File(directory, "index.json")
    private val legacyFile = File(storageDir, "saved-routes.json")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _isBlocked = MutableStateFlow(false)
    val isBlocked: Boolean get() = _isBlocked.value
    val isDiscardable: Boolean get() = _isBlocked.value
    private val _routes = MutableStateFlow<List<SavedRoute>>(emptyList())
    val routes: StateFlow<List<SavedRoute>> = _routes.asStateFlow()
    private var cached: Pair<String, RouteLine>? = null

    init {
        open()
    }

    private fun open() {
        if (!directory.exists()) directory.mkdirs()
        if (!SafeFileIO.existsAtomic(indexFile) && SafeFileIO.existsAtomic(legacyFile)) {
            migrateLegacy()
            return
        }
        if (!SafeFileIO.existsAtomic(indexFile) && !indexFile.exists()) {
            _routes.value = emptyList()
            _isBlocked.value = false
            _problem.value = null
            removeForgottenLines()
            return
        }
        try {
            val text = AtomicJsonStore.readTextOrNull(indexFile)
            if (text == null) {
                _isBlocked.value = true
                _problem.value = "Saved routes can't be read. Discard them to save new ones."
                return
            }
            val loaded = AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()),
                text
            )
            _routes.value = loaded
            _isBlocked.value = false
            _problem.value = null
            removeForgottenLines()
        } catch (_: Exception) {
            _isBlocked.value = true
            _problem.value = "Saved routes can't be read. Discard them to save new ones."
        }
    }

    private fun migrateLegacy() {
        try {
            val text = AtomicJsonStore.readTextOrNull(legacyFile) ?: return
            val legacy = AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()),
                text
            )
            val migrated = mutableListOf<SavedRoute>()
            for (route in legacy.take(MAX_ROUTES)) {
                val id = runCatching { UUID.fromString(route.id) }.getOrNull()?.toString() ?: UUID.randomUUID().toString()
                val pts = route.points
                if (pts.size >= 2) {
                    writeLine(id, pts)
                    val ends = listOf(pts.first(), pts.last())
                    val entry = route.copy(
                        id = id,
                        points = emptyList(),
                        ends = route.ends ?: ends,
                        hasMiddle = route.hasMiddle ?: (GPXExport.withoutEnds(pts, route.gaps, emptyList(), UUID.fromString(id)) != null)
                    )
                    migrated.add(entry)
                }
            }
            if (persistIndex(migrated)) {
                _routes.value = migrated
                _isBlocked.value = false
                _problem.value = null
                SafeFileIO.deleteAtomic(legacyFile)
                removeForgottenLines()
            }
        } catch (_: Exception) {
            _isBlocked.value = true
            _problem.value = "Saved routes can't be read. Discard them to save new ones."
        }
    }

    fun discardStored() {
        try {
            if (directory.exists()) directory.deleteRecursively()
            directory.mkdirs()
            _routes.value = emptyList()
            cached = null
            _isBlocked.value = false
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't remove the saved routes."
        }
    }

    fun add(file: GPXFile, fallbackName: String, nowMs: Long): String? {
        if (_isBlocked.value) return _problem.value ?: "Couldn't save the route on this phone."
        if (_routes.value.size >= MAX_ROUTES) {
            return "You already have $MAX_ROUTES saved routes. Remove one first."
        }
        val cleanFallback = fallbackName.trim().ifEmpty { "GPX route" }.take(FavouritesList.MAX_LABEL_LENGTH)
        val uuid = UUID.randomUUID()
        val id = uuid.toString()
        val route = SavedRoute(
            id = id,
            name = (file.name?.trim()?.takeIf { it.isNotEmpty() } ?: cleanFallback).take(FavouritesList.MAX_LABEL_LENGTH),
            points = emptyList(),
            gaps = file.gaps,
            waypoints = file.waypoints,
            distanceMetres = file.distanceMetres,
            createdAtMs = nowMs,
            longestGapMetres = file.longestGapMetres,
            recordedSeconds = file.recordedSeconds,
            elevation = file.elevation,
            ends = listOf(file.points.first(), file.points.last()),
            hasMiddle = GPXExport.withoutEnds(file.points, file.gaps, emptyList(), uuid) != null
        )
        return try {
            writeLine(id, file.points)
            val next = listOf(route) + _routes.value
            if (!persistIndex(next)) {
                SafeFileIO.deleteAtomic(lineFile(id))
                "Couldn't save the route on this phone."
            } else {
                _routes.value = next
                null
            }
        } catch (_: Exception) {
            SafeFileIO.deleteAtomic(lineFile(id))
            "Couldn't save the route on this phone."
        }
    }

    fun addGenerated(file: GPXFile, keep: Boolean, nowMs: Long): Pair<String?, String?> {
        if (_isBlocked.value) return null to (_problem.value ?: "Couldn't save the route on this phone.")
        val replaced = _routes.value.filter { it.generated == true }
        val retained = _routes.value.filterNot { it.generated == true }
        if (retained.size >= MAX_ROUTES) {
            return null to "You already have $MAX_ROUTES saved routes. Remove one first."
        }
        val uuid = UUID.randomUUID()
        val id = uuid.toString()
        val route = SavedRoute(
            id = id,
            name = (file.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Round trip").take(FavouritesList.MAX_LABEL_LENGTH),
            points = emptyList(),
            gaps = file.gaps,
            waypoints = file.waypoints,
            distanceMetres = file.distanceMetres,
            createdAtMs = nowMs,
            longestGapMetres = file.longestGapMetres,
            recordedSeconds = file.recordedSeconds,
            elevation = file.elevation,
            ends = listOf(file.points.first(), file.points.last()),
            hasMiddle = GPXExport.withoutEnds(file.points, file.gaps, emptyList(), uuid) != null,
            generated = if (keep) null else true
        )
        return try {
            writeLine(id, file.points)
            val next = listOf(route) + retained
            if (!persistIndex(next)) {
                SafeFileIO.deleteAtomic(lineFile(id))
                null to "Couldn't save the route on this phone."
            } else {
                _routes.value = next
                if (replaced.any { it.id == cached?.first }) cached = null
                replaced.forEach { SafeFileIO.deleteAtomic(lineFile(it.id)) }
                id to null
            }
        } catch (_: Exception) {
            SafeFileIO.deleteAtomic(lineFile(id))
            null to "Couldn't save the route on this phone."
        }
    }

    fun keepGenerated(id: String): Boolean {
        val target = _routes.value.firstOrNull { it.id == id && it.generated == true } ?: return false
        val next = _routes.value.map { if (it.id == target.id) it.copy(generated = null) else it }
        if (!persistIndex(next)) return false
        _routes.value = next
        return true
    }

    fun add(route: SavedRoute): String? {
        if (_isBlocked.value) return _problem.value ?: "Couldn't save routes on this phone."
        val uuid = runCatching { UUID.fromString(route.id) }.getOrNull() ?: UUID.randomUUID()
        val id = uuid.toString()
        val alreadyExists = _routes.value.any { it.id == id }
        if (!alreadyExists && _routes.value.size >= MAX_ROUTES) {
            return "You already have $MAX_ROUTES saved routes. Remove one first."
        }
        val pts = route.points
        if (pts.isNotEmpty()) {
            try {
                writeLine(id, pts)
            } catch (_: Exception) {
                _problem.value = "Couldn't save routes on this phone."
                return "Couldn't save routes on this phone."
            }
        }
        val entry = route.copy(
            id = id,
            points = emptyList(),
            ends = route.ends ?: if (pts.size >= 2) listOf(pts.first(), pts.last()) else null,
            hasMiddle = route.hasMiddle ?: if (pts.size >= 2) {
                GPXExport.withoutEnds(pts, route.gaps, emptyList(), uuid) != null
            } else {
                null
            }
        )
        val next = (listOf(entry) + _routes.value.filterNot { it.id == id }).take(MAX_ROUTES)
        return if (persistIndex(next)) {
            _routes.value = next
            null
        } else {
            if (!alreadyExists && pts.isNotEmpty()) SafeFileIO.deleteAtomic(lineFile(id))
            "Couldn't save routes on this phone."
        }
    }

    fun rename(id: String, to: String) {
        val clean = to.trim()
        if (clean.isEmpty()) return
        val next = _routes.value.map {
            if (it.id == id) it.copy(name = clean.take(FavouritesList.MAX_LABEL_LENGTH)) else it
        }
        if (next != _routes.value && persistIndex(next)) {
            _routes.value = next
        }
    }

    fun remove(id: String) = delete(id)

    fun delete(id: String) {
        val next = _routes.value.filterNot { it.id == id }
        if (!persistIndex(next)) return
        _routes.value = next
        if (cached?.first == id) cached = null
        SafeFileIO.deleteAtomic(lineFile(id))
    }

    fun leading(to: Coordinate): List<SavedRouteRef> = _routes.value.mapNotNull { route ->
        val ends = route.ends ?: return@mapNotNull null
        if (ends.size != 2) return@mapNotNull null
        val uuid = runCatching { UUID.fromString(route.id) }.getOrNull() ?: return@mapNotNull null
        when {
            ends[1].distanceTo(to) <= SAME_END_METRES -> SavedRouteRef(uuid.toString(), reversed = false)
            ends[0].distanceTo(to) <= SAME_END_METRES -> SavedRouteRef(uuid.toString(), reversed = true)
            else -> null
        }
    }

    fun name(ref: SavedRouteRef): String {
        val base = _routes.value.firstOrNull { it.id == ref.id }?.name.orEmpty()
        return if (ref.reversed) "$base, in reverse" else base
    }

    fun elevation(ref: SavedRouteRef): ElevationProfile? =
        _routes.value.firstOrNull { it.id == ref.id }?.elevation?.let {
            if (ref.reversed) it.reversed else it
        }

    fun waypoints(ref: SavedRouteRef): List<RouteWaypoint> {
        val route = _routes.value.firstOrNull { it.id == ref.id } ?: return emptyList()
        val pins = route.waypoints
        if (pins.isEmpty() || !ref.reversed) return pins
        return pins.reversed().map {
            it.copy(alongMetres = maxOf(route.distanceMetres - it.alongMetres, 0.0))
        }
    }

    fun followed(ref: SavedRouteRef): FollowedRoute? {
        val route = _routes.value.firstOrNull { it.id == ref.id } ?: return null
        val line = if (cached?.first == ref.id) {
            cached!!.second
        } else {
            val pts = pointsOf(ref.id) ?: return null
            val built = RouteLine.of(pts, seconds = route.recordedSeconds, gaps = route.gaps) ?: return null
            cached = ref.id to built
            built
        }
        return FollowedRoute(
            ref = ref,
            name = route.name,
            line = if (ref.reversed) line.reversed() else line,
            waypoints = waypoints(ref)
        )
    }

    fun pointsOf(id: String): List<Coordinate>? {
        return try {
            val text = AtomicJsonStore.readTextOrNull(lineFile(id)) ?: return null
            val values = AtomicJsonStore.json.decodeFromString(
                ListSerializer(Double.serializer()),
                text
            )
            if (values.size % 2 != 0) return null
            val pts = ArrayList<Coordinate>(values.size / 2)
            var i = 0
            while (i < values.size) {
                val c = Coordinate.of(values[i], values[i + 1]) ?: return null
                pts.add(c)
                i += 2
            }
            pts
        } catch (_: Exception) {
            null
        }
    }

    fun gpx(id: String, withoutEnds: Boolean): String? {
        val route = _routes.value.firstOrNull { it.id == id } ?: return null
        val pts = pointsOf(id) ?: return null
        if (pts.size < 2) return null
        val uuid = runCatching { UUID.fromString(id) }.getOrNull() ?: return null
        if (!withoutEnds) {
            return GPXExport.route(route.name, pts, route.gaps, route.waypoints)
        }
        val trimmed = GPXExport.withoutEnds(pts, route.gaps, route.waypoints, uuid) ?: return null
        return GPXExport.route("", trimmed.points, trimmed.gaps, trimmed.waypoints)
    }

    private fun lineFile(id: String): File = File(directory, "$id.json")

    private fun writeLine(id: String, points: List<Coordinate>) {
        if (!directory.exists()) directory.mkdirs()
        val flat = ArrayList<Double>(points.size * 2)
        for (p in points) {
            flat.add(p.latitude)
            flat.add(p.longitude)
        }
        AtomicJsonStore.write(
            lineFile(id),
            AtomicJsonStore.json.encodeToString(
                ListSerializer(Double.serializer()),
                flat
            )
        )
    }

    private fun persistIndex(value: List<SavedRoute>): Boolean = try {
        if (!directory.exists()) directory.mkdirs()
        AtomicJsonStore.write(
            indexFile,
            AtomicJsonStore.json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(SavedRoute.serializer()),
                value
            )
        )
        _problem.value = null
        true
    } catch (_: Exception) {
        _problem.value = "Couldn't update your saved routes."
        false
    }

    private fun removeForgottenLines() {
        val known = _routes.value.map { it.id }.toSet()
        val files = directory.listFiles() ?: return
        for (f in files) {
            val stem = when {
                f.name == "index.json" || f.name == "index.json.bak" -> continue
                f.name.endsWith(".json") -> f.name.removeSuffix(".json")
                f.name.endsWith(".json.bak") -> f.name.removeSuffix(".json.bak")
                else -> continue
            }
            val isUuid = runCatching { UUID.fromString(stem) }.isSuccess
            if (isUuid && stem !in known) {
                SafeFileIO.deleteAtomic(File(directory, "$stem.json"))
            }
        }
    }

    sealed class Contents {
        data class Route(val file: GPXFile) : Contents()
        data class Plan(val plan: RidePlan) : Contents()
    }

    companion object {
        const val MAX_ROUTES = 30
        const val SAME_END_METRES = 800.0

        fun read(bytes: ByteArray): Result<Contents> {
            if (bytes.size > GPXFile.MAX_BYTES) return Result.failure(GPXFile.Problem.TooLarge())
            GPXExport.readPlan(bytes)?.let { return Result.success(Contents.Plan(it)) }
            return try {
                Result.success(Contents.Route(GPXFile.parse(bytes)))
            } catch (p: GPXFile.Problem) {
                Result.failure(p)
            }
        }

        fun problemMessage(problem: GPXFile.Problem): String = when (problem) {
            is GPXFile.Problem.TooLarge -> "That file is too large to import."
            is GPXFile.Problem.Unreadable -> "That file couldn't be read as GPX."
            is GPXFile.Problem.NoLine -> "That file has no track or route to follow."
            is GPXFile.Problem.TooSparse ->
                "That file only has points far apart, so it doesn't show which roads to take. Export it as a track instead."
        }
    }
}

class RideHistoryStore(
    storageDir: File,
    private val pendingPrefs: android.content.SharedPreferences? = null
) {
    private val activeFile = File(storageDir, "ride-history.json")
    private val archiveFile = File(storageDir, "ride-archive.json")
    private val archiveTotalsFile = File(storageDir, "ride-archive-totals.json")

    private data class Recording(
        val id: RideId,
        val startedAtMs: Long,
        val consentEpoch: String,
        var title: String,
        val accumulator: RideAccumulator,
        var revision: Int,
        var lastFlushMs: Long,
        var about: RideAbout?
    )

    private var recording: Recording? = null
    private var activeBlocked: Boolean = false
    private var archiveBlocked: Boolean = false
    val isBlocked: Boolean
        get() = activeBlocked || archiveBlocked

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _rides = MutableStateFlow(loadChecked(activeFile))
    val rides: StateFlow<List<RideSummary>> = _rides.asStateFlow()

    private val _archived = MutableStateFlow(loadChecked(archiveFile))
    val archived: StateFlow<List<RideSummary>> = _archived.asStateFlow()

    private val _archiveTotals = MutableStateFlow(loadArchiveTotals())
    val archiveTotals: StateFlow<RideHistoryArchive> = _archiveTotals.asStateFlow()

    val isRecording: Boolean get() = recording != null

    fun discardStored(): Boolean {
        val activeOk = SafeFileIO.deleteAtomic(activeFile)
        val archiveOk = SafeFileIO.deleteAtomic(archiveFile)
        val totalsOk = SafeFileIO.deleteAtomic(archiveTotalsFile)
        if (!activeOk || !archiveOk || !totalsOk) {
            _problem.value = "Couldn't remove saved ride history on this phone."
            return false
        }
        recording = null
        _rides.value = emptyList()
        _archived.value = emptyList()
        _archiveTotals.value = RideHistoryArchive()
        activeBlocked = false
        archiveBlocked = false
        _problem.value = null
        pendingPrefs?.edit {
            remove(KEY_OPT_OUT_PENDING)
            remove(KEY_FINISH_PENDING)
        }
        return true
    }

    fun begin(
        id: RideId,
        startedAtMs: Long,
        nowMs: Long,
        consentEpoch: String = "local",
        title: String = "Ride",
        about: RideAbout? = null
    ) {
        recording = Recording(
            id = id,
            startedAtMs = startedAtMs,
            consentEpoch = consentEpoch,
            title = title,
            accumulator = RideAccumulator(),
            revision = 0,
            lastFlushMs = nowMs,
            about = about
        )
        checkpoint(id, nowMs)
    }

    fun add(id: RideId, fix: LocationFix, nowMs: Long) {
        val rec = recording ?: return
        if (rec.id != id) return
        rec.accumulator.add(fix)
        if (nowMs - rec.lastFlushMs >= DRAFT_INTERVAL_MS) {
            checkpoint(id, nowMs)
        }
    }

    fun breakSegment(id: RideId) {
        val rec = recording ?: return
        if (rec.id != id) return
        rec.accumulator.breakSegment()
    }

    fun describe(id: RideId, about: RideAbout) {
        val rec = recording
        if (rec != null && rec.id == id) {
            rec.about = about
        }
        val next = _rides.value.map { if (it.id == id) it.copy(about = about) else it }
        if (next != _rides.value) {
            _rides.value = next
            persist(activeFile, next)
        }
    }

    fun resume(
        id: RideId,
        startedAtMs: Long,
        baselineSeconds: Double,
        baselineMetres: Double,
        nowMs: Long,
        consentEpoch: String = "local",
        title: String = "Ride",
        about: RideAbout? = null
    ) {
        val existing = _rides.value.firstOrNull { it.id == id }
        val rec = Recording(
            id = id,
            startedAtMs = existing?.startedAtMs ?: startedAtMs,
            consentEpoch = existing?.consentEpoch ?: consentEpoch,
            title = existing?.title ?: title,
            accumulator = RideAccumulator(
                baselineSeconds = existing?.activeSeconds ?: baselineSeconds,
                baselineMetres = existing?.estimatedMetres ?: baselineMetres
            ),
            revision = existing?.revision ?: 0,
            lastFlushMs = nowMs,
            about = existing?.about ?: about
        )
        recording = rec
    }

    fun checkpoint(id: RideId, nowMs: Long) {
        val rec = recording ?: return
        if (rec.id != id) return
        rec.revision += 1
        rec.lastFlushMs = nowMs
        record(
            RideSummary(
                id = rec.id,
                title = rec.title,
                startedAtMs = rec.startedAtMs,
                lastObservedAtMs = nowMs,
                activeSeconds = rec.accumulator.activeSeconds,
                estimatedMetres = rec.accumulator.estimatedMetres,
                outcome = RideSummary.Outcome.INTERRUPTED,
                revision = rec.revision,
                consentEpoch = rec.consentEpoch,
                about = rec.about
            ),
            nowMs = nowMs
        )
    }

    fun finish(id: RideId, outcome: RideSummary.Outcome, nowMs: Long): RideSummary? {
        val rec = recording ?: return null
        if (rec.id != id) return null
        recording = null
        rec.revision += 1
        val summary = RideSummary(
            id = rec.id,
            title = rec.title,
            startedAtMs = rec.startedAtMs,
            lastObservedAtMs = nowMs,
            activeSeconds = rec.accumulator.activeSeconds,
            estimatedMetres = rec.accumulator.estimatedMetres,
            outcome = outcome,
            revision = rec.revision,
            consentEpoch = rec.consentEpoch,
            about = rec.about
        )
        record(summary, nowMs)
        return summary
    }

    fun discardCurrentRecording() {
        recording?.id?.let { discardActive(it) }
    }

    fun discardActive(id: RideId) {
        if (recording?.id == id) recording = null
        delete(id)
    }

    fun record(summary: RideSummary, nowMs: Long) {
        if (isBlocked) return
        val combined = _rides.value + summary
        val kept = RideHistoryPolicy.pruned(combined, nowMs)
        val keptIds = kept.map { it.id }.toSet()
        var totals = _archiveTotals.value
        for (old in _rides.value.sortedByDescending { it.revision }) {
            if (old.id !in keptIds) totals = totals.adding(old)
        }
        if (totals != _archiveTotals.value) {
            _archiveTotals.value = totals
            persistArchiveTotals(totals)
        }
        _rides.value = kept
        persist(activeFile, kept)
    }

    fun archive(id: RideId) {
        if (isBlocked) return
        val item = _rides.value.firstOrNull { it.id == id } ?: return
        val nextActive = _rides.value.filterNot { it.id == id }
        val nextArchive = (listOf(item) + _archived.value.filterNot { it.id == id }).take(200)
        val totals = _archiveTotals.value.adding(item)
        _rides.value = nextActive
        _archived.value = nextArchive
        _archiveTotals.value = totals
        persist(activeFile, nextActive)
        persist(archiveFile, nextArchive)
        persistArchiveTotals(totals)
    }

    fun delete(id: RideId) {
        if (recording?.id == id) recording = null
        val archivedItem = _archived.value.firstOrNull { it.id == id }
        val nextActive = _rides.value.filterNot { it.id == id }
        val nextArchive = _archived.value.filterNot { it.id == id }
        _rides.value = nextActive
        _archived.value = nextArchive
        if (archivedItem != null) {
            val remainingLongest = if (_archiveTotals.value.rides - 1 == nextArchive.size) {
                nextArchive.maxOfOrNull { it.estimatedMetres.takeIf { m -> m.isFinite() && m > 0.0 } ?: 0.0 } ?: 0.0
            } else {
                null
            }
            val updatedTotals = _archiveTotals.value.removing(archivedItem, remainingLongestMetres = remainingLongest)
            _archiveTotals.value = updatedTotals
            persistArchiveTotals(updatedTotals)
        }
        persist(activeFile, nextActive)
        persist(archiveFile, nextArchive)
    }

    fun forgetDestinationNames() {
        recording?.let {
            it.title = if (it.about?.isFree == true) "Free ride" else "Ride"
            it.about = it.about?.copy(title = null)
        }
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

    fun exportJson(): String {
        return AtomicJsonStore.json.encodeToString(
            HistoryExportPayload.serializer(),
            HistoryExportPayload(_rides.value, _archived.value, _archiveTotals.value)
        )
    }

    fun clearAll() {
        discardStored()
    }

    private fun loadChecked(file: File): List<RideSummary> = try {
        val text = AtomicJsonStore.readTextOrNull(file) ?: return emptyList()
        AtomicJsonStore.json.decodeFromString(ListSerializer(RideSummary.serializer()), text)
    } catch (_: Exception) {
        if (file == activeFile) activeBlocked = true else archiveBlocked = true
        _problem.value = "Saved ride history couldn't be read."
        emptyList()
    }

    private fun loadArchiveTotals(): RideHistoryArchive = try {
        AtomicJsonStore.readTextOrNull(archiveTotalsFile)?.let {
            AtomicJsonStore.json.decodeFromString(RideHistoryArchive.serializer(), it)
        }
    } catch (_: Exception) {
        null
    } ?: RideHistoryArchive()

    private fun persistArchiveTotals(totals: RideHistoryArchive) {
        try {
            AtomicJsonStore.write(archiveTotalsFile, AtomicJsonStore.json.encodeToString(RideHistoryArchive.serializer(), totals))
        } catch (_: Exception) {
            _problem.value = "Couldn't save ride history totals on this phone."
        }
    }

    private fun load(file: File): List<RideSummary> = try {
        AtomicJsonStore.readTextOrNull(file)?.let {
            AtomicJsonStore.json.decodeFromString(
                ListSerializer(RideSummary.serializer()),
                it
            )
        }
    } catch (_: Exception) {
        null
    } ?: emptyList()

    private fun persist(file: File, value: List<RideSummary>) {
        if (if (file == activeFile) activeBlocked else archiveBlocked) return
        try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    ListSerializer(RideSummary.serializer()),
                    value
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save ride history on this phone."
        }
    }

    companion object {
        const val DRAFT_INTERVAL_MS = 60_000L
        const val KEY_OPT_OUT_PENDING = "historyOptOutPending"
        const val KEY_FINISH_PENDING = "historyFinishPending"
    }

    @Serializable
    private data class HistoryExportPayload(
        val rides: List<RideSummary>,
        val archived: List<RideSummary>,
        val totals: RideHistoryArchive
    )
}

class RideTrackStore(storageDir: File) {
    private val dir = File(storageDir, "tracks")
    private val indexFile = File(dir, "index.json")
    private val writeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _tracks = MutableStateFlow<List<RideTrackMetadata>>(emptyList())
    val tracks: StateFlow<List<RideTrackMetadata>> = _tracks.asStateFlow()

    private var active: RideTrack? = null
    private var activePoints = mutableListOf<TrackPoint>()
    private var lastCheckpointMs: Long = 0L
    private var breakNextPoint = false
    private var hitLimit = false
    private var incomplete = false
    private var isUnavailable = false
    private val pendingFinishTokens = mutableMapOf<RideId, Long>()
    private val finishTokenSeq = java.util.concurrent.atomic.AtomicLong(0L)

    init {
        loadIndex()
    }

    fun awaitPendingWrites() {
        runCatching { writeExecutor.submit {}.get() }
    }

    private fun loadIndex() {
        if (!dir.exists()) {
            _tracks.value = emptyList()
            isUnavailable = false
            return
        }
        val files = dir.listFiles()
        if (files == null) {
            isUnavailable = true
            _tracks.value = emptyList()
            return
        }
        isUnavailable = false
        val fromIndex = try {
            AtomicJsonStore.readTextOrNull(indexFile)?.let {
                AtomicJsonStore.json.decodeFromString(ListSerializer(RideTrackMetadata.serializer()), it)
            }
        } catch (_: Exception) {
            null
        }
        val diskIds = files
            .filter {
                it.isFile && it.name != "index.json" && it.name != "index.json.bak" &&
                    (it.name.endsWith(".json") || it.name.endsWith(".json.bak"))
            }
            .map { RideId(it.name.removeSuffix(".bak").removeSuffix(".json")) }
            .toSet()
        val merged = mutableListOf<RideTrackMetadata>()
        val known = mutableSetOf<RideId>()
        var dirty = fromIndex == null
        fromIndex.orEmpty().forEach { meta ->
            if (meta.rideId in diskIds) {
                if ((meta.finishing || meta.endedAtMs == null) && !meta.unreadable) {
                    val reloaded = loadRaw(meta.rideId)
                    if (reloaded != null) {
                        val reconciled = RideTrackMetadata.from(reloaded).copy(
                            about = meta.about ?: reloaded.about,
                            finishing = false,
                            unreadable = false
                        )
                        merged.add(reconciled)
                        if (reconciled != meta) dirty = true
                    } else {
                        merged.add(meta.copy(unreadable = true, finishing = false))
                        dirty = true
                    }
                } else {
                    merged.add(meta)
                }
                known.add(meta.rideId)
            } else {
                dirty = true
            }
        }
        diskIds.forEach { id ->
            if (id !in known) {
                val loaded = loadRaw(id)
                if (loaded != null) {
                    merged.add(RideTrackMetadata.from(loaded))
                } else {
                    isUnavailable = true
                }
                dirty = true
            }
        }
        val sorted = merged.sortedByDescending { it.startedAtMs }
        _tracks.value = sorted
        if (dirty) persistIndex(sorted)
        if (!isUnavailable && sorted.none { it.endedAtMs == null }) {
            pruneOld()
        }
    }

    fun closeAbandonedDrafts() {
        val ids: List<RideId>
        val token: Long
        synchronized(this) {
            val activeId = active?.rideId
            val drafts = _tracks.value.filter { it.endedAtMs == null && it.rideId != activeId && !it.unreadable }
            if (drafts.isEmpty()) return
            ids = drafts.map { it.rideId }
            token = finishTokenSeq.incrementAndGet()
            ids.forEach { pendingFinishTokens[it] = token }
            val marked = _tracks.value.map { if (it.rideId in ids) it.copy(finishing = true) else it }
            _tracks.value = marked
            persistIndex(marked)
        }
        writeExecutor.execute {
            val updates = mutableMapOf<RideId, RideTrackMetadata>()
            val unreadableIds = mutableSetOf<RideId>()
            for (id in ids) {
                val isCurrent = synchronized(this) { pendingFinishTokens[id] == token }
                if (!isCurrent) continue
                val track = loadRaw(id)
                if (track == null) {
                    unreadableIds.add(id)
                    continue
                }
                if (track.endedAtMs != null) {
                    updates[id] = RideTrackMetadata.from(track)
                    continue
                }
                val closed = track.copy(
                    endedAtMs = track.points.lastOrNull()?.timestampMs ?: track.startedAtMs,
                    complete = false
                )
                if (writeTrack(closed)) {
                    updates[id] = RideTrackMetadata.from(closed)
                }
            }
            synchronized(this) {
                var changed = false
                val next = _tracks.value.map { meta ->
                    if (pendingFinishTokens[meta.rideId] == token) {
                        pendingFinishTokens.remove(meta.rideId)
                        changed = true
                        when {
                            updates.containsKey(meta.rideId) -> updates[meta.rideId]!!
                            meta.rideId in unreadableIds -> meta.copy(finishing = false, unreadable = true)
                            else -> meta.copy(finishing = false)
                        }
                    } else {
                        meta
                    }
                }
                ids.forEach { if (pendingFinishTokens[it] == token) pendingFinishTokens.remove(it) }
                if (changed) {
                    _tracks.value = next
                    persistIndex(next)
                }
            }
        }
    }

    fun begin(rideId: RideId, startedAtMs: Long, consentEpoch: String = "local", about: RideAbout? = null) {
        active = RideTrack(
            rideId = rideId,
            points = emptyList(),
            startedAtMs = startedAtMs,
            endedAtMs = null,
            complete = false,
            about = about,
            consentEpoch = consentEpoch
        )
        activePoints = mutableListOf()
        lastCheckpointMs = startedAtMs
        breakNextPoint = false
        hitLimit = false
        incomplete = false
    }

    fun resume(rideId: RideId) {
        if (active?.rideId == rideId) {
            breakNextPoint = true
            return
        }
        val existing = load(rideId) ?: return
        active = existing.copy(endedAtMs = null, complete = false)
        activePoints = existing.points.toMutableList()
        lastCheckpointMs = existing.points.lastOrNull()?.timestampMs ?: existing.startedAtMs
        breakNextPoint = true
        hitLimit = existing.points.size >= RideTrack.MAX_POINTS_PER_TRACK
        incomplete = !existing.complete || hitLimit
    }

    fun add(rideId: RideId, point: TrackPoint, nowMs: Long) {
        val current = active ?: return
        if (current.rideId != rideId) return
        if (activePoints.size >= RideTrack.MAX_POINTS_PER_TRACK) {
            hitLimit = true
            incomplete = true
            active = current.copy(complete = false)
            return
        }
        val prev = activePoints.lastOrNull()
        val isGap = breakNextPoint || (prev != null && point.timestampMs - prev.timestampMs > RideTrack.SEGMENT_GAP_MS)
        activePoints.add(point.copy(newSegment = isGap || point.newSegment))
        breakNextPoint = false
        if (nowMs - lastCheckpointMs >= RideTrack.CHECKPOINT_INTERVAL_MS) {
            checkpoint(rideId, nowMs)
        }
    }

    fun breakSegment(rideId: RideId) {
        if (active?.rideId == rideId) breakNextPoint = true
    }

    fun describe(rideId: RideId, about: RideAbout) {
        synchronized(this) {
            if (active?.rideId == rideId) {
                active = active?.copy(about = about)
            }
            val next = _tracks.value.map { if (it.rideId == rideId) it.copy(about = about) else it }
            if (next != _tracks.value) {
                _tracks.value = next
                persistIndex(next)
            }
        }
    }

    fun checkpoint(rideId: RideId, nowMs: Long) {
        val current = active ?: return
        if (current.rideId != rideId || activePoints.isEmpty()) return
        val snapshot = current.copy(points = activePoints.toList(), endedAtMs = null, complete = false)
        lastCheckpointMs = nowMs
        val meta = RideTrackMetadata.from(snapshot)
        writeExecutor.execute {
            if (writeTrack(snapshot)) {
                synchronized(this) {
                    if (pendingFinishTokens.containsKey(rideId)) return@synchronized
                    upsertMetadata(meta)
                }
            }
        }
    }

    fun finish(rideId: RideId, endedAtMs: Long, complete: Boolean = true) {
        val current = active ?: return
        if (current.rideId != rideId) return
        active = null
        val capped = activePoints.takeLast(RideTrack.MAX_POINTS_PER_TRACK)
        val finalComplete = complete && !hitLimit && !incomplete
        activePoints = mutableListOf()
        hitLimit = false
        incomplete = false
        if (capped.isEmpty()) return
        val finalTrack = current.copy(points = capped, endedAtMs = endedAtMs, complete = finalComplete)
        val pendingMeta = RideTrackMetadata.from(finalTrack).copy(finishing = true)
        val token = finishTokenSeq.incrementAndGet()
        synchronized(this) {
            pendingFinishTokens[rideId] = token
            upsertMetadata(pendingMeta)
        }
        writeExecutor.execute {
            val ok = writeTrack(finalTrack)
            synchronized(this) {
                if (pendingFinishTokens[rideId] != token) return@synchronized
                pendingFinishTokens.remove(rideId)
                if (ok) {
                    upsertMetadata(RideTrackMetadata.from(finalTrack))
                    pruneOld()
                } else {
                    upsertMetadata(RideTrackMetadata.from(finalTrack.copy(endedAtMs = null, complete = false)))
                }
            }
        }
    }

    fun save(track: RideTrack) {
        if (track.points.isEmpty()) return
        val capped = track.copy(
            points = track.points.takeLast(RideTrack.MAX_POINTS_PER_TRACK),
            startedAtMs = if (track.startedAtMs > 0L) track.startedAtMs else track.points.first().timestampMs
        )
        awaitPendingWrites()
        writeTrack(capped)
        synchronized(this) {
            upsertMetadata(RideTrackMetadata.from(capped))
            pruneOld()
        }
    }

    fun load(rideId: RideId): RideTrack? {
        if (active?.rideId == rideId && activePoints.isNotEmpty()) {
            return active!!.copy(points = activePoints.toList())
        }
        awaitPendingWrites()
        return loadRaw(rideId)
    }

    private fun loadRaw(rideId: RideId): RideTrack? {
        val file = File(dir, "${rideId.raw}.json")
        return try {
            AtomicJsonStore.readTextOrNull(file)?.let {
                AtomicJsonStore.json.decodeFromString(RideTrack.serializer(), it)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun forgetDestinationNames() {
        awaitPendingWrites()
        active = active?.let { it.copy(about = it.about?.copy(title = null)) }
        val removedIds = mutableSetOf<RideId>()
        var scrubProblem: String? = null
        val candidateIds = dir.listFiles { f ->
            f.isFile && f.name != "index.json" && f.name != "index.json.bak" &&
                (f.name.endsWith(".json") || f.name.endsWith(".json.bak"))
        }.orEmpty()
            .map { RideId(it.name.removeSuffix(".bak").removeSuffix(".json")) }
            .toSet()
        candidateIds.forEach { id ->
            val file = File(dir, "${id.raw}.json")
            val parsed = try {
                AtomicJsonStore.readTextOrNull(file)?.let {
                    AtomicJsonStore.json.decodeFromString(RideTrack.serializer(), it)
                }
            } catch (_: Exception) {
                null
            }
            if (parsed == null) {
                if (deleteTrackFile(id)) {
                    removedIds.add(id)
                } else {
                    scrubProblem = "Couldn't remove a saved GPS track containing a destination name."
                }
            } else if (parsed.about?.title != null) {
                val scrubbed = parsed.copy(about = parsed.about?.copy(title = null))
                if (!writeTrack(scrubbed)) {
                    if (deleteTrackFile(id)) {
                        removedIds.add(id)
                        scrubProblem = scrubProblem ?: "Couldn't rewrite a saved GPS track to forget its destination name, so it was removed."
                    } else {
                        scrubProblem = "Couldn't remove a saved GPS track containing a destination name."
                    }
                }
            }
        }
        synchronized(this) {
            var changed = removedIds.isNotEmpty()
            val next = _tracks.value.mapNotNull { meta ->
                if (meta.rideId in removedIds) {
                    null
                } else if (meta.about?.title != null) {
                    changed = true
                    meta.copy(about = meta.about?.copy(title = null))
                } else {
                    meta
                }
            }
            if (changed) {
                _tracks.value = next
                persistIndex(next)
            }
            if (scrubProblem != null) {
                _problem.value = scrubProblem
            }
        }
    }

    fun discardActive() {
        val activeId = synchronized(this) { active?.rideId } ?: return
        delete(activeId)
    }

    fun delete(rideId: RideId) {
        awaitPendingWrites()
        synchronized(this) {
            pendingFinishTokens.remove(rideId)
            if (active?.rideId == rideId) {
                active = null
                activePoints = mutableListOf()
                hitLimit = false
                incomplete = false
            }
            deleteTrackFile(rideId)
            val next = _tracks.value.filterNot { it.rideId == rideId }
            _tracks.value = next
            persistIndex(next)
        }
    }

    fun clearAll() {
        awaitPendingWrites()
        synchronized(this) {
            pendingFinishTokens.clear()
        }
        active = null
        activePoints = mutableListOf()
        hitLimit = false
        incomplete = false
        isUnavailable = false
        dir.deleteRecursively()
        _tracks.value = emptyList()
    }

    private fun deleteTrackFile(rideId: RideId): Boolean =
        SafeFileIO.deleteAtomic(File(dir, "${rideId.raw}.json"))

    private fun writeTrack(track: RideTrack): Boolean {
        dir.mkdirs()
        return try {
            AtomicJsonStore.write(
                File(dir, "${track.rideId.raw}.json"),
                AtomicJsonStore.json.encodeToString(RideTrack.serializer(), track)
            )
            _problem.value = null
            true
        } catch (_: Exception) {
            _problem.value = "Couldn't save GPS track on this phone."
            false
        }
    }

    private fun upsertMetadata(meta: RideTrackMetadata) {
        val next = (listOf(meta) + _tracks.value.filterNot { it.rideId == meta.rideId })
            .sortedByDescending { it.startedAtMs }
        _tracks.value = next
        persistIndex(next)
    }

    private fun persistIndex(list: List<RideTrackMetadata>) {
        dir.mkdirs()
        try {
            AtomicJsonStore.write(
                indexFile,
                AtomicJsonStore.json.encodeToString(ListSerializer(RideTrackMetadata.serializer()), list)
            )
        } catch (_: Exception) {
            _problem.value = "Couldn't save GPS track index on this phone."
        }
    }

    private fun pruneOld() {
        if (isUnavailable) return
        val kept = _tracks.value.sortedByDescending { it.startedAtMs }.take(RideTrack.MAX_TRACKS)
        val removed = _tracks.value.filter { it !in kept }
        if (removed.isNotEmpty()) {
            removed.forEach { deleteTrackFile(it.rideId) }
            _tracks.value = kept
            persistIndex(kept)
        }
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
        SafeFileIO.deleteAtomic(file)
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

    private fun load(): ParkedBikeLocation? = try {
        AtomicJsonStore.readTextOrNull(file)?.let {
            AtomicJsonStore.json.decodeFromString(ParkedBikeLocation.serializer(), it)
        }
    } catch (_: Exception) {
        null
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
    var isBlocked: Boolean = false
        private set
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<IncomingItem>> = _items.asStateFlow()

    val waiting: List<IncomingItem>
        get() = _items.value.filter { it.status != IncomingStatus.RESERVED }

    fun discardStored(): Boolean {
        val ok = SafeFileIO.deleteAtomic(file)
        if (!ok) {
            _problem.value = "Couldn't remove waiting places on this phone."
            return false
        }
        _items.value = emptyList()
        isBlocked = false
        _problem.value = null
        return true
    }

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
                .filter { isCurrentTimestamp(it.receivedAtMs, nowMs) }
                .take(MAX_ITEMS)
            val before = _items.value
            _items.value = next
            if (!persist(next)) _items.value = before
            return refreshed
        }
        val stored = item.copy(label = cleanedLabel)
        val next = (listOf(stored) + _items.value)
            .filter { isCurrentTimestamp(it.receivedAtMs, nowMs) }
            .take(MAX_ITEMS)
        val before = _items.value
        _items.value = next
        if (!persist(next)) _items.value = before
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
        val before = _items.value
        _items.value = next
        if (!persist(next)) _items.value = before
    }

    fun setStatus(id: String, status: IncomingStatus, failureReason: String? = null) {
        val next = _items.value.map { item ->
            if (item.id == id) item.copy(status = status, failureReason = failureReason) else item
        }
        val before = _items.value
        _items.value = next
        if (!persist(next)) _items.value = before
    }

    fun consume(id: String) = remove(id)

    fun remove(id: String) {
        val next = _items.value.filterNot { it.id == id }
        val before = _items.value
        _items.value = next
        if (!persist(next)) _items.value = before
    }

    fun prune(nowMs: Long) {
        val before = _items.value
        val next = before.filter { isCurrentTimestamp(it.receivedAtMs, nowMs) }.take(MAX_ITEMS)
        if (next != before) {
            _items.value = next
            if (!persist(next)) _items.value = before
        }
    }

    private fun isCurrentTimestamp(receivedAtMs: Long, nowMs: Long): Boolean =
        nowMs - receivedAtMs < MAX_AGE_MS && receivedAtMs <= nowMs + FUTURE_SKEW_MS

    private fun load(): List<IncomingItem> {
        val loaded = try {
            val text = AtomicJsonStore.readTextOrNull(file) ?: return emptyList()
            AtomicJsonStore.json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(IncomingItem.serializer()),
                text
            )
        } catch (_: Exception) {
            isBlocked = true
            _problem.value = "Waiting places couldn't be read."
            return emptyList()
        }
        return loaded.map { if (it.status == IncomingStatus.RESERVED) it.copy(status = IncomingStatus.PENDING) else it }
    }

    private fun persist(value: List<IncomingItem>): Boolean {
        if (isBlocked) return false
        return try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(IncomingItem.serializer()),
                    value
                )
            )
            _problem.value = null
            true
        } catch (_: Exception) {
            _problem.value = "Couldn't save waiting places on this phone."
            false
        }
    }

    companion object {
        const val MAX_ITEMS = 10
        const val MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L
        const val FUTURE_SKEW_MS: Long = 300_000L
    }
}

@Serializable
data class HeldLegRecord(
    val from: Coordinate,
    val to: Coordinate,
    val madeAtMs: Long
)

@Serializable
data class HeldRideRecord(
    val rideId: RideId,
    val savedAtMs: Long,
    val activeMadeAtMs: Long? = null,
    val activePoints: List<Coordinate> = emptyList(),
    val blockedRoads: List<BlockedRoad> = emptyList(),
    val legs: List<HeldLegRecord> = emptyList()
)

class HeldRoutes(
    storageDir: File,
    private val isEnabled: () -> Boolean = { true }
) {
    private val file = File(storageDir, "held-routes.json")
    private val activeFile = File(storageDir, "held-active.json")
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _items = MutableStateFlow<List<SavedRoute>>(emptyList())
    val items: StateFlow<List<SavedRoute>>
        get() {
            ensureLoaded()
            return _items.asStateFlow()
        }
    private var activeRecord: HeldRideRecord? = null
    private var hasRead = false

    private fun ensureLoaded() {
        if (hasRead) return
        hasRead = true
        _items.value = load()
        activeRecord = loadActive()
    }

    fun reopen() {
        hasRead = false
        ensureLoaded()
    }

    fun hold(route: SavedRoute) {
        if (!isEnabled()) return
        ensureLoaded()
        val next = (listOf(route) + _items.value).take(5)
        _items.value = next
        persist(next)
    }

    fun holdActive(
        rideId: RideId,
        points: List<Coordinate>,
        blockedRoads: List<BlockedRoad>,
        nowMs: Long,
        legs: List<HeldLegRecord>? = null
    ) {
        if (!isEnabled()) return
        ensureLoaded()
        val existing = activeRecord?.takeIf { it.rideId == rideId }
        val sameLine = existing != null && existing.activePoints == points
        val madeAt = when {
            sameLine -> existing.activeMadeAtMs ?: existing.savedAtMs
            else -> nowMs
        }
        val record = HeldRideRecord(
            rideId = rideId,
            savedAtMs = nowMs,
            activeMadeAtMs = madeAt,
            activePoints = points,
            blockedRoads = blockedRoads,
            legs = legs ?: existing?.legs.orEmpty()
        )
        activeRecord = record
        persistActive(record)
    }

    fun keepLegs(among: List<Coordinate>, rideId: RideId, nowMs: Long) {
        if (!isEnabled()) return
        ensureLoaded()
        val existing = activeRecord?.takeIf { it.rideId == rideId } ?: return
        val kept = existing.legs.filter { it.from in among && it.to in among }
        if (kept.size == existing.legs.size) return
        val updated = existing.copy(legs = kept, savedAtMs = nowMs)
        activeRecord = updated
        persistActive(updated)
    }

    fun activeFor(rideId: RideId, nowMs: Long): HeldRideRecord? {
        ensureLoaded()
        val rec = activeRecord ?: return null
        if (rec.rideId != rideId) return null
        val madeAt = rec.activeMadeAtMs ?: rec.savedAtMs
        val ageMs = nowMs - madeAt
        return if (ageMs in -300_000L until LIFETIME_MS) rec else null
    }

    fun blockedFor(rideId: RideId, nowMs: Long): List<BlockedRoad> =
        activeFor(rideId, nowMs)?.blockedRoads.orEmpty()

    fun clearRide(rideId: RideId) {
        ensureLoaded()
        if (activeRecord?.rideId == rideId) {
            activeRecord = null
            SafeFileIO.deleteAtomic(activeFile)
        }
    }

    fun clear(id: String) {
        ensureLoaded()
        val next = _items.value.filterNot { it.id == id }
        _items.value = next
        persist(next)
    }

    fun clearAll() {
        hasRead = true
        _items.value = emptyList()
        activeRecord = null
        SafeFileIO.deleteAtomic(file)
        SafeFileIO.deleteAtomic(activeFile)
    }

    private fun persistActive(record: HeldRideRecord) {
        try {
            AtomicJsonStore.write(activeFile, AtomicJsonStore.json.encodeToString(HeldRideRecord.serializer(), record))
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save active route for recovery."
        }
    }

    private fun loadActive(): HeldRideRecord? = try {
        AtomicJsonStore.readTextOrNull(activeFile)?.let {
            AtomicJsonStore.json.decodeFromString(HeldRideRecord.serializer(), it)
        }
    } catch (_: Exception) {
        null
    }

    private fun load(): List<SavedRoute> = try {
        AtomicJsonStore.readTextOrNull(file)?.let {
            AtomicJsonStore.json.decodeFromString(
                ListSerializer(SavedRoute.serializer()),
                it
            )
        }
    } catch (_: Exception) {
        null
    } ?: emptyList()

    private fun persist(value: List<SavedRoute>) {
        try {
            AtomicJsonStore.write(
                file,
                AtomicJsonStore.json.encodeToString(
                    ListSerializer(SavedRoute.serializer()),
                    value
                )
            )
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save active route for recovery."
        }
    }

    companion object {
        const val LIFETIME_MS: Long = 24L * 3_600L * 1_000L
    }
}
