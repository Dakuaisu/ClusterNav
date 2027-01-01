package com.clusternav.core.group

import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class GroupInvite(val secret: ByteArray) {
    init {
        require(secret.size == SECRET_BYTES) { "Group secret must be $SECRET_BYTES bytes" }
    }

    fun link(relayHost: String): String {
        val text = Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
        return "https://$relayHost/join#$text"
    }

    val room: String
        get() = hkdfSha256(secret, "clusternav group room v1".encodeToByteArray(), 16)
            .joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xFF) }

    internal val keyBytes: ByteArray
        get() = hkdfSha256(secret, "clusternav group key v1".encodeToByteArray(), 32)

    override fun equals(other: Any?): Boolean =
        this === other || (other is GroupInvite && secret.contentEquals(other.secret))

    override fun hashCode(): Int = secret.contentHashCode()

    companion object {
        const val SECRET_BYTES = 16
        private val random = SecureRandom()

        fun generate(): GroupInvite {
            val bytes = ByteArray(SECRET_BYTES)
            random.nextBytes(bytes)
            return GroupInvite(bytes)
        }

        fun fromSecretText(text: String): GroupInvite? {
            if (text.length != 22) return null
            val b64 = text.replace('-', '+').replace('_', '/')
            if (b64.any { !(it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/') }) {
                return null
            }
            val data = try {
                Base64.getDecoder().decode("$b64==")
            } catch (_: Exception) {
                return null
            }
            return if (data.size == SECRET_BYTES) GroupInvite(data) else null
        }

        fun fromFragment(hash: String): String? {
            if (!hash.startsWith('#') || hash.length < 23) return null
            val candidate = hash.substring(1, 23)
            val after = if (hash.length > 23) hash[23] else null
            // Reject fragments that merely start with 22 valid characters followed by more base64url chars.
            if (after != null && (after in 'A'..'Z' || after in 'a'..'z' || after in '0'..'9' || after == '-' || after == '_')) {
                return null
            }
            return if (fromSecretText(candidate) != null) candidate else null
        }

        fun fromMessage(message: String): GroupInvite? {
            val parsed = GroupLink.parse(message)
            return (parsed as? GroupLink.Invitation)?.invite
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        internal fun hkdfSha256(ikm: ByteArray, info: ByteArray, outputBytes: Int): ByteArray {
            val prk = hmacSha256(ByteArray(32), ikm)
            val okm = ByteArray(outputBytes)
            var t = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < outputBytes) {
                val input = t + info + byteArrayOf(counter.toByte())
                t = hmacSha256(prk, input)
                val copyLen = minOf(t.size, outputBytes - offset)
                t.copyInto(okm, offset, 0, copyLen)
                offset += copyLen
                counter += 1
            }
            return okm
        }
    }
}

sealed class GroupLink {
    data class Invitation(val invite: GroupInvite, val relay: String?) : GroupLink()
    data object Incomplete : GroupLink()

    companion object {
        private val linkRegex = Regex(
            "(?:https://([a-z0-9.-]+)/join|n250ride://group)/?(?:\\?([^#\\s]*))?(?:#([a-z0-9_-]*))?",
            RegexOption.IGNORE_CASE
        )
        private val relayParamRegex = Regex("(?:^|&)relay=([a-z0-9.-]+)", RegexOption.IGNORE_CASE)
        private val inviteShapeRegex = Regex(
            "(?:https?://[a-z0-9.-]+(?::[0-9]{1,5})?/join/?(?:\\?|#|\\s|$)|n250ride://(?:group|join)\\b)",
            RegexOption.IGNORE_CASE
        )
        private val portInviteRegex = Regex(
            "(?:https?://[a-z0-9.-]+:[0-9]{1,5}/join(?:/|\\?|#|\\s|$)|n250ride://group\\?[^\\s#]*relay=[a-z0-9.-]+(?::|%3A)[0-9]{1,5})",
            RegexOption.IGNORE_CASE
        )

        fun looksLikeInvite(message: String): Boolean =
            parse(message) != null || inviteShapeRegex.containsMatchIn(message)

        fun hasUnsupportedPort(message: String): Boolean =
            portInviteRegex.containsMatchIn(message)

        fun problemForUnparsedInvite(message: String): String? = when {
            hasUnsupportedPort(message) ->
                "Invitations with a port number aren't supported. Ask for a standard invitation link."
            looksLikeInvite(message) ->
                "That invitation link couldn't be read. Ask for it to be sent again."
            else -> null
        }

        fun parse(message: String, ownRelay: String? = null): GroupLink? {
            var isIncomplete = false
            for (match in linkRegex.findAll(message)) {
                val host = match.groups[1]?.value?.lowercase(Locale.ROOT)
                val query = match.groups[2]?.value
                val frag = match.groups[3]?.value
                val invite = frag?.let { GroupInvite.fromSecretText(it) }
                if (invite != null) {
                    val named = query?.let { relayParamRegex.find(it)?.groupValues?.get(1)?.lowercase(Locale.ROOT) }
                    return Invitation(invite, host ?: named)
                }
                if (host != null) {
                    if (ownRelay != null && host.equals(ownRelay, ignoreCase = true)) {
                        isIncomplete = true
                    }
                } else if (!frag.isNullOrEmpty()) {
                    isIncomplete = true
                }
            }
            return if (isIncomplete) Incomplete else null
        }
    }
}
