package com.clusternav.core.navigation

import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import kotlinx.coroutines.flow.StateFlow

enum class NavigationMode {
    GOOGLE_MAPS,
    OWN_NAVIGATION
}

data class NavigationSourceState(
    val mode: NavigationMode,
    val state: NavigationState = NavigationState.Idle,
    val snapshot: NavigationSnapshot? = null,
    val statusDetail: String? = null
)

interface NavigationSource {
    val mode: NavigationMode
    val state: StateFlow<NavigationSourceState>
    fun start()
    fun stop()
}
