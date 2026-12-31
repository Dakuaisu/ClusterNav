package com.clusternav.core.link

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.ReconnectPolicy
import kotlin.time.Duration

class BikeLinkLifecycle {
    sealed class EndReason {
        data object Interrupted : EndReason()
        data class Incompatible(val failure: BikeLinkFailure) : EndReason()
    }

    sealed class EndAction {
        data class Retry(val attempt: Int, val delay: Duration) : EndAction()
        data class Fail(val failure: BikeLinkFailure) : EndAction()
    }

    data class BeginResult(val epoch: Int, val replaced: String?)

    var target: String? = null
        private set
    var epoch: Int = 0
        private set
    var retryAttempt: Int = 0
        private set
    var validatedEpoch: Int? = null
        private set
    private var active = false
    val isActive: Boolean get() = active

    fun begin(deviceId: String): BeginResult {
        if (isCurrent(deviceId)) return BeginResult(epoch, null)
        val replaced = target?.takeIf { it != deviceId }
        if (replaced != null) retryAttempt = 0
        target = deviceId
        epoch += 1
        validatedEpoch = null
        active = true
        return BeginResult(epoch, replaced)
    }

    fun retire() {
        epoch += 1
        validatedEpoch = null
        active = false
    }

    fun forget() {
        retire()
        retryAttempt = 0
        target = null
    }

    fun owns(deviceId: String, epoch: Int): Boolean =
        deviceId == target && epoch == this.epoch

    fun isCurrent(deviceId: String): Boolean =
        active && deviceId == target

    fun resetRetryBudget() {
        retryAttempt = 0
    }

    fun end(deviceId: String, reason: EndReason, retryWith: ReconnectPolicy?): EndAction? {
        if (!isCurrent(deviceId)) return null
        retire()
        return when (reason) {
            is EndReason.Incompatible -> EndAction.Fail(reason.failure)
            is EndReason.Interrupted -> {
                if (retryWith == null) return EndAction.Fail(BikeLinkFailure.ConnectTimeout)
                val next = retryAttempt + 1
                val delay = retryWith.delayBeforeAttempt(next)
                    ?: return EndAction.Fail(BikeLinkFailure.GaveUp(retryAttempt))
                retryAttempt = next
                EndAction.Retry(next, delay)
            }
        }
    }

    fun validated(deviceId: String, epoch: Int): Boolean {
        if (!owns(deviceId, epoch) || !isCurrent(deviceId) || validatedEpoch != null) return false
        validatedEpoch = epoch
        return true
    }

    fun resetValidation(deviceId: String, epoch: Int) {
        if (owns(deviceId, epoch) && isCurrent(deviceId)) validatedEpoch = null
    }
}
