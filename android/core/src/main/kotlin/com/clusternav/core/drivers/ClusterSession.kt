package com.clusternav.core.drivers

import com.clusternav.core.input.HandlebarEvent

sealed class ClusterStep {
    data class Listen(val characteristic: String) : ClusterStep()
    data class Read(val characteristic: String) : ClusterStep()
    data class Write(val bytes: ByteArray, val characteristic: String, val response: Boolean) : ClusterStep() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Write) return false
            return bytes.contentEquals(other.bytes) &&
                characteristic == other.characteristic &&
                response == other.response
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + characteristic.hashCode()
            result = 31 * result + response.hashCode()
            return result
        }
    }

    data class Wait(val milliseconds: Int) : ClusterStep()
    data class Timer(val milliseconds: Int) : ClusterStep()
    data class Remember(val key: ByteArray) : ClusterStep() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Remember) return false
            return key.contentEquals(other.key)
        }

        override fun hashCode(): Int = key.contentHashCode()
    }

    data object Ready : ClusterStep()
    data class Button(val event: HandlebarEvent) : ClusterStep()
    data class Refuse(val reason: String) : ClusterStep()
}

interface ClusterSession {
    fun start(): List<ClusterStep>
    fun received(bytes: ByteArray, characteristic: String): List<ClusterStep>
    fun timedOut(): List<ClusterStep> = emptyList()
}
