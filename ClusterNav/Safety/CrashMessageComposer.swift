import MessageUI
import RideCore
import SwiftUI

struct CrashMessageComposer: UIViewControllerRepresentable {
    let recipient: String
    let draft: String
    let finished: (MessageComposeResult) -> Void
    @Environment(\.dismiss) private var dismiss

    static func draft(fix: AdmittedFix?, now: MonotonicInstant) -> String {
        let text = "I may need help. Please contact me. This message was prepared by ClusterNav."
        guard let fix, fix.measuredAt <= now, now < fix.expiresAt,
              (0...50).contains(fix.sample.horizontalAccuracy) else { return text }
        let point = fix.sample.coordinate
        let position = String(format: "%.6f,%.6f", locale: Locale(identifier: "en_US_POSIX"), point.latitude, point.longitude)
        return text + "\nMy location: https://maps.apple.com/?q=" + position
    }

    func makeCoordinator() -> Coordinator { Coordinator { finished($0); dismiss() } }

    func makeUIViewController(context: Context) -> MFMessageComposeViewController {
        let controller = MFMessageComposeViewController()
        controller.messageComposeDelegate = context.coordinator
        controller.recipients = [recipient]
        controller.body = draft
        return controller
    }

    func updateUIViewController(_ controller: MFMessageComposeViewController, context: Context) {}

    final class Coordinator: NSObject, MFMessageComposeViewControllerDelegate {
        private let finish: (MessageComposeResult) -> Void
        init(finish: @escaping (MessageComposeResult) -> Void) { self.finish = finish }
        func messageComposeViewController(_ controller: MFMessageComposeViewController, didFinishWith result: MessageComposeResult) {
            finish(result)
        }
    }
}
