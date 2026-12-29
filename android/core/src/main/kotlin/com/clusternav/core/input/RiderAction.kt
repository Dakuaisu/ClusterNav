package com.clusternav.core.input

import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Serializable
enum class GroupQuickNote(val wireValue: String) {
    FUEL("fuel"),
    WAIT("wait"),
    PULL_OVER("pullOver"),
    GO_ON("goOn"),
    ALL_GOOD("allGood"),
    HELP("help")
}

@Serializable
enum class RiderAction {
    REPEAT_INSTRUCTION,
    SKIP_STOP,
    ROAD_BLOCKED,
    TOGGLE_VOICE,
    RECENTRE_MAP,
    ZOOM_IN,
    ZOOM_OUT,
    TELL_GROUP_FUEL,
    TELL_GROUP_WAIT,
    TELL_GROUP_PULL_OVER,
    TELL_GROUP_GO_ON,
    TELL_GROUP_ALL_GOOD;

    val note: GroupQuickNote?
        get() = when (this) {
            TELL_GROUP_FUEL -> GroupQuickNote.FUEL
            TELL_GROUP_WAIT -> GroupQuickNote.WAIT
            TELL_GROUP_PULL_OVER -> GroupQuickNote.PULL_OVER
            TELL_GROUP_GO_ON -> GroupQuickNote.GO_ON
            TELL_GROUP_ALL_GOOD -> GroupQuickNote.ALL_GOOD
            else -> null
        }

    val mayRepeat: Boolean
        get() = this == ZOOM_IN || this == ZOOM_OUT

    val guardTime: Duration
        get() = when {
            mayRepeat -> Duration.ZERO
            this == SKIP_STOP || this == ROAD_BLOCKED || note != null -> 5.seconds
            else -> 1_500.milliseconds
        }

    val title: String
        get() = when (this) {
            REPEAT_INSTRUCTION -> "Repeat the direction"
            SKIP_STOP -> "Skip the next stop"
            ROAD_BLOCKED -> "Road blocked ahead"
            TOGGLE_VOICE -> "Spoken directions on or off"
            RECENTRE_MAP -> "Re-centre the map"
            ZOOM_IN -> "Zoom the map in"
            ZOOM_OUT -> "Zoom the map out"
            TELL_GROUP_FUEL -> "Tell the group: stopping for fuel"
            TELL_GROUP_WAIT -> "Tell the group: wait for me"
            TELL_GROUP_PULL_OVER -> "Tell the group: pulling over"
            TELL_GROUP_GO_ON -> "Tell the group: go on without me"
            TELL_GROUP_ALL_GOOD -> "Tell the group: all good"
        }
}
