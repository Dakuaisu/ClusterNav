import SwiftUI

extension View {
    /// Reports every touch in the window without taking any. A SwiftUI drag of no distance does take them: on iOS 26 the
    /// buttons of a list below it stop working.
    func onAnyTouch(_ action: @escaping @MainActor () -> Void) -> some View { background(TouchWatcher(action: action)) }
}

private struct TouchWatcher: UIViewRepresentable {
    let action: @MainActor () -> Void

    func makeUIView(context: Context) -> Host { Host() }
    func updateUIView(_ view: Host, context: Context) { view.watcher.action = action }
    static func dismantleUIView(_ view: Host, coordinator: ()) { view.watcher.view?.removeGestureRecognizer(view.watcher) }

    final class Host: UIView {
        let watcher = Watcher()
        override func didMoveToWindow() {
            super.didMoveToWindow()
            isUserInteractionEnabled = false
            watcher.view?.removeGestureRecognizer(watcher)
            window?.addGestureRecognizer(watcher)
        }
    }

    final class Watcher: UIGestureRecognizer {
        var action: (@MainActor () -> Void)?

        init() {
            super.init(target: nil, action: nil)
            (cancelsTouchesInView, delaysTouchesBegan, delaysTouchesEnded) = (false, false, false)
        }

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
            action?()
            state = .failed
        }

        override func canPrevent(_ other: UIGestureRecognizer) -> Bool { false }
        override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }
    }
}
