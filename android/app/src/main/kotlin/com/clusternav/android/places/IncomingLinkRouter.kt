package com.clusternav.android.places

import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.persistence.IncomingStatus
import com.clusternav.core.destinations.MapLinkParser
import com.clusternav.core.destinations.MapLinkResult
import com.clusternav.core.domain.RideClock
import com.clusternav.core.group.GroupLink
import com.clusternav.core.session.DestinationProvenance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

class IncomingLinkRouter(
    private val inbox: IncomingInbox,
    private val ownNav: OwnNavigationController,
    private val expander: ShortLinkExpander,
    private val clock: RideClock,
    private val scope: CoroutineScope,
    private val isOtherModeActive: () -> Boolean = { false }
) {
    private val _linkMessage = MutableStateFlow<String?>(null)
    val linkMessage: StateFlow<String?> = _linkMessage.asStateFlow()

    fun clearMessage() {
        _linkMessage.value = null
    }

    fun handleSharedText(raw: String): Boolean {
        val bounded = MapLinkParser.boundedShareText(raw)
        if (GroupLink.looksLikeInvite(bounded)) return false
        return when (val parsed = MapLinkParser.parse(bounded)) {
            is MapLinkResult.Place -> {
                val label = parsed.name ?: String.format(
                    Locale.ROOT,
                    "%.5f, %.5f",
                    parsed.coordinate.latitude,
                    parsed.coordinate.longitude
                )
                val stored = inbox.add(
                    IncomingItem(
                        text = bounded,
                        receivedAtMs = clock.wallNowMs,
                        coordinate = parsed.coordinate,
                        label = label,
                        provenance = DestinationProvenance.SHARED
                    ),
                    clock.wallNowMs
                )
                openIfIdleOrQueue(stored)
                true
            }
            is MapLinkResult.NeedsExpansion -> {
                val stored = inbox.add(
                    IncomingItem(
                        text = bounded,
                        receivedAtMs = clock.wallNowMs,
                        link = parsed.url,
                        label = null,
                        provenance = DestinationProvenance.SHARED
                    ),
                    clock.wallNowMs
                )
                _linkMessage.value = "Expanding shared link…"
                scope.launch {
                    val expanded = expander.expand(parsed.url)
                    val res = expanded?.let { MapLinkParser.parse(it) }
                    if (res is MapLinkResult.Place) {
                        val label = res.name ?: String.format(
                            Locale.ROOT,
                            "%.5f, %.5f",
                            res.coordinate.latitude,
                            res.coordinate.longitude
                        )
                        inbox.resolve(stored.id, res.coordinate, label)
                        val refreshed = inbox.items.value.firstOrNull { it.id == stored.id && it.isResolved }
                        if (refreshed != null) {
                            openIfIdleOrQueue(refreshed)
                        } else {
                            _linkMessage.value = null
                        }
                    } else {
                        inbox.setStatus(stored.id, IncomingStatus.FAILED, "Couldn't open that short link.")
                        _linkMessage.value = "Couldn't open that short link. It stays in Waiting places."
                    }
                }
                true
            }
            null -> false
        }
    }

    fun openItem(item: IncomingItem) {
        val coord = item.coordinate ?: return
        inbox.setStatus(item.id, IncomingStatus.RESERVED)
        _linkMessage.value = null
        ownNav.propose(
            coordinate = coord,
            label = item.label ?: String.format(Locale.ROOT, "%.5f, %.5f", coord.latitude, coord.longitude),
            provenance = item.provenance,
            inboxItemId = item.id
        )
    }

    private fun openIfIdleOrQueue(item: IncomingItem) {
        val ui = ownNav.ui.value
        val canOpen = ui.phase == OwnRidePhase.IDLE && ui.recoveryOffer == null && !isOtherModeActive()
        if (canOpen) {
            openItem(item)
        } else {
            _linkMessage.value = "Saved to Waiting places — open it when you're ready or from Ride details."
        }
    }
}
