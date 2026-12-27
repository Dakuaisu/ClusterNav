import CallKit

/// Whether a phone call is ringing, dialling or connected. iOS tells apps only the
/// call's state, never the caller's name or number.
@MainActor
final class CallMonitor: NSObject, CXCallObserverDelegate {
    var onChange: ((_ active: Bool, _ anotherBegan: Bool) -> Void)?
    private let observer = CXCallObserver()
    private var known: Set<UUID> = []

    override init() {
        super.init()
        known = Set(observer.calls.filter { !$0.hasEnded }.map(\.uuid))
        observer.setDelegate(self, queue: .main)
    }

    var callInProgress: Bool { observer.calls.contains { !$0.hasEnded } }

    nonisolated func callObserver(_ callObserver: CXCallObserver, callChanged call: CXCall) {
        let id = call.uuid, hasEnded = call.hasEnded
        MainActor.assumeIsolated {
            let began = !hasEnded && known.insert(id).inserted
            if hasEnded { known.remove(id) }
            onChange?(callInProgress, began)
        }
    }
}
