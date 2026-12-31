package com.clusternav.core.car

data class CarResolvedAlert(
    val text: String,
    val urgent: Boolean,
    val isGroupSOS: Boolean = false
)

class CarAlertQueue {
    private class Pending(
        val urgent: Boolean,
        val groupSOS: Boolean,
        val currentText: () -> String?
    )

    private val alerts = mutableListOf<Pending>()
    private var current: Pending? = null

    fun enqueue(urgent: Boolean, currentText: () -> String?) {
        enqueue(Pending(urgent = urgent, groupSOS = false, currentText = currentText))
    }

    fun enqueueGroupSOS(currentText: () -> String?) {
        enqueue(Pending(urgent = true, groupSOS = true, currentText = currentText))
    }

    private fun enqueue(alert: Pending) {
        if (alert.urgent) {
            val idx = alerts.indexOfFirst { !it.urgent }
            if (idx >= 0) alerts.add(idx, alert) else alerts.add(alert)
        } else {
            alerts.add(alert)
        }
    }

    fun revalidate(): Boolean {
        alerts.removeAll { it.currentText() == null }
        val active = current ?: return false
        if (active.currentText() == null) {
            current = null
            return true
        }
        return false
    }

    fun removeAll() {
        alerts.clear()
        current = null
    }

    fun endGuidance(keepActiveGroupSOS: Boolean = false) {
        alerts.removeAll { !it.groupSOS }
        if (!(keepActiveGroupSOS && current?.groupSOS == true)) {
            interruptCurrent()
        }
    }

    fun interruptCurrent() {
        val active = current ?: return
        current = null
        if (active.groupSOS && active.currentText() != null) {
            alerts.add(0, active)
        }
    }

    fun finishCurrent() {
        current = null
    }

    fun next(): CarResolvedAlert? {
        current = null
        while (alerts.isNotEmpty()) {
            val candidate = alerts.removeAt(0)
            val text = candidate.currentText()
            if (text != null) {
                current = candidate
                return CarResolvedAlert(text = text, urgent = candidate.urgent, isGroupSOS = candidate.groupSOS)
            }
        }
        return null
    }
}
