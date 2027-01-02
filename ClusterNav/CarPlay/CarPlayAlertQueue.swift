@MainActor
struct CarPlayResolvedAlert: Equatable {
    let text: String
    let urgent: Bool
}

@MainActor
struct CarPlayAlertQueue {
    private struct Pending {
        let urgent: Bool
        let groupSOS: Bool
        let currentText: () -> String?
    }

    private var alerts: [Pending] = []
    private var current: Pending?

    mutating func enqueue(urgent: Bool, currentText: @escaping () -> String?) {
        enqueue(Pending(urgent: urgent, groupSOS: false, currentText: currentText))
    }

    private mutating func enqueue(_ alert: Pending) {
        if alert.urgent { alerts.insert(alert, at: alerts.firstIndex { !$0.urgent } ?? alerts.endIndex) }
        else { alerts.append(alert) }
    }

    mutating func enqueueGroupSOS(currentText: @escaping () -> String?) {
        enqueue(Pending(urgent: true, groupSOS: true, currentText: currentText))
    }

    @discardableResult
    mutating func revalidate() -> Bool {
        alerts.removeAll { $0.currentText() == nil }
        guard let current, current.currentText() == nil else { return false }
        self.current = nil
        return true
    }

    mutating func removeAll() { alerts.removeAll(); current = nil }

    @discardableResult
    mutating func endGuidance() -> Bool {
        alerts.removeAll { !$0.groupSOS }
        guard let current, !current.groupSOS || current.currentText() == nil else { return false }
        interruptCurrent()
        return true
    }

    mutating func interruptCurrent() {
        guard let current else { return }
        self.current = nil
        if current.groupSOS, current.currentText() != nil { alerts.insert(current, at: 0) }
    }

    mutating func finishCurrent() { current = nil }

    mutating func next() -> CarPlayResolvedAlert? {
        current = nil
        while !alerts.isEmpty {
            let next = alerts.removeFirst()
            if let text = next.currentText() {
                current = next
                return CarPlayResolvedAlert(text: text, urgent: next.urgent)
            }
        }
        return nil
    }
}
