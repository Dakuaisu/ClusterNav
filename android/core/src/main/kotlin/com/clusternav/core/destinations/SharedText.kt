package com.clusternav.core.destinations

import com.clusternav.core.group.GroupInvite

object SharedText {
    fun isPlaceOrInvitation(text: String): Boolean {
        if (MapLinkParser.parse(text) is MapLinkResult.Place) return true
        return GroupInvite.fromMessage(text) != null
    }

    fun pick(texts: List<String>): String? {
        val bounded = texts.map(MapLinkParser::boundedShareText)
        bounded.firstOrNull(::isPlaceOrInvitation)?.let { return it }
        bounded.firstOrNull { MapLinkParser.parse(it) != null }?.let { return it }
        val together = MapLinkParser.boundedShareText(bounded.joinToString(" "))
        return if (isPlaceOrInvitation(together) || MapLinkParser.parse(together) != null) together else null
    }
}
