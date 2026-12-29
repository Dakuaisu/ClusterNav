package com.clusternav.core.guidance

import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
enum class DrivingSide {
    LEFT,
    RIGHT
}

@Serializable
enum class DrivingSidePreference {
    AUTOMATIC,
    LEFT,
    RIGHT;

    fun resolved(regionCode: String? = Locale.getDefault().country): DrivingSide = when (this) {
        LEFT -> DrivingSide.LEFT
        RIGHT -> DrivingSide.RIGHT
        AUTOMATIC -> if (regionCode?.uppercase(Locale.ROOT) in keepsLeft) {
            DrivingSide.LEFT
        } else {
            DrivingSide.RIGHT
        }
    }

    companion object {
        val keepsLeft: Set<String> = setOf(
            "AG", "AI", "AU", "BB", "BD", "BM", "BN", "BS", "BT", "BW", "CC", "CK", "CX", "CY", "DM",
            "FJ", "FK", "GB", "GD", "GG", "GY", "HK", "ID", "IE", "IM", "IN", "JE", "JM", "JP", "KE",
            "KI", "KN", "KY", "LC", "LK", "LS", "MO", "MS", "MT", "MU", "MV", "MW", "MY", "MZ", "NA",
            "NF", "NP", "NR", "NU", "NZ", "PG", "PK", "PN", "SB", "SC", "SG", "SH", "SR", "SZ", "TC",
            "TH", "TK", "TL", "TO", "TT", "TV", "TZ", "UG", "VC", "VG", "VI", "WS", "ZA", "ZM", "ZW"
        )
    }
}
