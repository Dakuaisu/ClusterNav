package com.clusternav.android.vault

import kotlinx.serialization.Serializable

@Serializable
data class VaultDocument(
    val id: String,
    val kind: Kind,
    val title: String,
    val expiryMs: Long? = null,
    val addedMs: Long,
    val contentType: ContentType,
    val size: Int
) {
    @Serializable
    enum class Kind(val title: String) {
        REGISTRATION("RC"),
        INSURANCE("Insurance"),
        PUC("PUC"),
        LICENCE("Licence"),
        OTHER("Other")
    }

    @Serializable
    enum class ContentType(val mime: String) {
        PDF("application/pdf"),
        IMAGE("image/jpeg")
    }
}

enum class VaultError {
    LOCKED,
    MISSING,
    KEY_LOST,
    CORRUPT,
    UNSUPPORTED_SCHEMA,
    TOO_MANY,
    TOO_LARGE,
    INVALID_IMAGE,
    UNAVAILABLE
}

class VaultException(val error: VaultError, message: String = error.name) : Exception(message)
