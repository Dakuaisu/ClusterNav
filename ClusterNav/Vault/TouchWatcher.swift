import SwiftUI

extension View {
    /// Reports every touch in the window without taking any. A SwiftUI drag of no distance does take them: on iOS 26 the
    /// buttons of a list below it stop working.
    func onAnyTouch(_ action: @escaping @MainActor () -> Void) -> some View { background(TouchWatcher(action: action)) }
}

struct TouchWatcher: UIViewRepresentable {
    let action: @MainActor () -> Void

    func makeUIView(context: Context) -> Host { Host() }
    func updateUIView(_ view: Host, context: Context) { view.action = action }
    static func dismantleUIView(_ view: Host, coordinator: ()) { view.detach() }

    final class Host: UIView {
        var action: (@MainActor () -> Void)?
        private weak var watcher: Watcher?
        func detach() {
            guard let watcher else { return }
            watcher.hosts.remove(self)
            if watcher.hosts.allObjects.isEmpty { watcher.view?.removeGestureRecognizer(watcher) }
            self.watcher = nil
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            isUserInteractionEnabled = false
            detach()
            guard let window else { return }
            let shared = window.gestureRecognizers?.first { $0 is Watcher } as? Watcher ?? Watcher()
            shared.hosts.add(self)
            if shared.view == nil { window.addGestureRecognizer(shared) }
            watcher = shared
        }
    }

    final class Watcher: UIGestureRecognizer {
        let hosts = NSHashTable<Host>.weakObjects()

        init() {
            super.init(target: nil, action: nil)
            (cancelsTouchesInView, delaysTouchesBegan, delaysTouchesEnded) = (false, false, false)
        }

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
            hosts.allObjects.first?.action?()
            state = .failed
        }

        override func canPrevent(_ other: UIGestureRecognizer) -> Bool { false }
        override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }
    }
}
