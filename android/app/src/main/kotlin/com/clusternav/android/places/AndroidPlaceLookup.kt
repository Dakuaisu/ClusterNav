package com.clusternav.android.places

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.group.GroupLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

data class FoundPlace(
    val title: String,
    val subtitle: String,
    val coordinate: Coordinate
)

class AndroidPlaceLookup(
    private val context: Context,
    private val searchBackend: (suspend (String, Int) -> Result<List<FoundPlace>>)? = null
) {
    val isAvailable: Boolean
        get() = searchBackend != null || Geocoder.isPresent()

    suspend fun search(query: String, maxResults: Int = 6): Result<List<FoundPlace>> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext Result.success(emptyList())
            if (GroupLink.looksLikeInvite(trimmed)) {
                return@withContext Result.failure(
                    IllegalArgumentException("That looks like a group invitation, not a place.")
                )
            }
            if (searchBackend != null) {
                return@withContext searchBackend.invoke(trimmed, maxResults)
            }
            if (!Geocoder.isPresent()) {
                return@withContext Result.failure(
                    IllegalStateException("This phone has no built-in place lookup service. Paste coordinates, a Plus Code or a map link instead.")
                )
            }
            val geocoder = Geocoder(context, Locale.getDefault())
            val addresses = fetchByName(geocoder, trimmed, maxResults)
                ?: return@withContext Result.failure(
                    IllegalStateException("Couldn't reach place lookup right now. Paste coordinates, a Plus Code or long-press the map.")
                )
            val places = addresses.mapNotNull { addr -> toPlace(addr, trimmed) }
            Result.success(places)
        }

    suspend fun reverse(coordinate: Coordinate): String? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        val geocoder = Geocoder(context, Locale.getDefault())
        val addresses = fetchByLocation(geocoder, coordinate, 1) ?: return@withContext null
        val addr = addresses.firstOrNull() ?: return@withContext null
        listOfNotNull(addr.featureName, addr.thoroughfare, addr.subLocality, addr.locality)
            .distinct()
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString(", ")
            .ifBlank { addr.getAddressLine(0) }
    }

    internal fun toPlace(addr: Address, fallback: String): FoundPlace? {
        if (!addr.hasLatitude() || !addr.hasLongitude()) return null
        val coord = Coordinate.of(addr.latitude, addr.longitude) ?: return null
        val title = listOfNotNull(addr.featureName, addr.thoroughfare, addr.locality)
            .firstOrNull { !it.isNullOrBlank() } ?: fallback
        val subtitle = (0..addr.maxAddressLineIndex)
            .mapNotNull { addr.getAddressLine(it) }
            .joinToString(", ")
        return FoundPlace(title = title, subtitle = subtitle, coordinate = coord)
    }

    @Suppress("DEPRECATION")
    private suspend fun fetchByName(geocoder: Geocoder, query: String, max: Int): List<Address>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        geocoder.getFromLocationName(query, max, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (cont.isActive) cont.resume(addresses)
                            }

                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        } else {
            runCatching { geocoder.getFromLocationName(query, max) }.getOrNull()
        }

    @Suppress("DEPRECATION")
    private suspend fun fetchByLocation(geocoder: Geocoder, coord: Coordinate, max: Int): List<Address>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        geocoder.getFromLocation(coord.latitude, coord.longitude, max, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (cont.isActive) cont.resume(addresses)
                            }

                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        } else {
            runCatching { geocoder.getFromLocation(coord.latitude, coord.longitude, max) }.getOrNull()
        }
}
