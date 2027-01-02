import SwiftUI
import UIKit

/// Sees the keys of a remote that works as a Bluetooth keyboard. iOS hands a key to whatever has the keyboard focus and
/// then up its chain, but SwiftUI leaves the application object and the app delegate out of that. So this view, which
/// nobody sees, holds the focus while keys are wanted. It passes every key on and keeps none.
struct HandlebarKeys: UIViewRepresentable {
    let handlebar: HandlebarCoordinator
    private let isListening: Bool

    init(handlebar: HandlebarCoordinator) {
        self.handlebar = handlebar
        isListening = handlebar.wantsKeys
    }

    func makeUIView(context: Context) -> HandlebarKeyView { HandlebarKeyView(handlebar: handlebar) }

    func updateUIView(_ view: HandlebarKeyView, context: Context) { view.isListening = isListening }
}

final class HandlebarKeyView: UIView {
    private let handlebar: HandlebarCoordinator
    private var becameActive: NotificationToken?

    var isListening = false {
        didSet { if isListening != oldValue { isListening ? takeFocus() : giveUpFocus() } }
    }

    init(handlebar: HandlebarCoordinator) {
        self.handlebar = handlebar
        super.init(frame: .zero)
        isAccessibilityElement = false
        becameActive = NotificationToken(UIApplication.didBecomeActiveNotification) { [weak self] _ in
            MainActor.assumeIsolated { self?.takeFocus() }
        }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("made in code only") }

    override var canBecomeFirstResponder: Bool { isListening }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        takeFocus()
    }

    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        for key in presses.compactMap(\.key) { handlebar.key(usage: key.keyCode.rawValue, modifiers: key.modifierFlags) }
        super.pressesBegan(presses, with: event)
    }

    /// Not at once: SwiftUI may be in the middle of drawing, and a text field may still be giving the focus up.
    private func takeFocus() {
        Task { @MainActor [weak self] in
            guard let self, isListening, handlebar.wantsKeys, window != nil, !isFirstResponder else { return }
            becomeFirstResponder()
        }
    }

    private func giveUpFocus() {
        Task { @MainActor [weak self] in
            guard let self, !isListening, isFirstResponder else { return }
            resignFirstResponder()
        }
    }
}
