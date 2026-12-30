@MainActor
struct CarPlayResolvedAlert: Equatable {
    let text: String
    let urgent: Bool
}

@MainActor
struct CarPlayAlertQueue {
    private struct Pending {
        let urgent: Bool
        let currentText: () -> String?
    }

    private var alerts: [Pending] = []

    mutating func enqueue(urgent: Bool, currentText: @escaping () -> String?) {
        let alert = Pending(urgent: urgent, currentText: currentText)
        if urgent { alerts.insert(alert, at: alerts.firstIndex { !$0.urgent } ?? alerts.endIndex) }
        else { alerts.append(alert) }
    }

    mutating func revalidate() { alerts.removeAll { $0.currentText() == nil } }
    mutating func removeAll() { alerts.removeAll() }

    mutating func next() -> CarPlayResolvedAlert? {
        while !alerts.isEmpty {
            let next = alerts.removeFirst()
            if let text = next.currentText() { return CarPlayResolvedAlert(text: text, urgent: next.urgent) }
        }
        return nil
    }
}
