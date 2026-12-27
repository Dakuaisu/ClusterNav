import Observation
import RideCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// "Share → ClusterNav" from Apple Maps, Google Maps, WhatsApp and others. Finds a
/// location or a group invitation in what was shared, leaves it for the app, and asks the
/// rider to open ClusterNav (iOS does not let share extensions open their app).
final class ShareViewController: UIViewController {
    private let status = ShareStatus()
    private var reading: Task<Void, Never>?

    override func viewDidLoad() {
        super.viewDidLoad()
        let host = UIHostingController(rootView: ShareView(status: status) { [weak self] in
            // Done before there was anything to see means that it isn't wanted any more.
            self?.reading?.cancel()
            self?.extensionContext?.completeRequest(returningItems: nil)
        })
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        reading = Task { await collect(providers) }
    }

    /// At most this many attachments are read. Info.plist allows as many links.
    static let maxProviders = 8

    private func collect(_ providers: [NSItemProvider]) async {
        var texts: [String] = []
        for provider in providers.prefix(Self.maxProviders) {
            let text = await Self.text(from: provider)
            guard !Task.isCancelled else { return }
            if let text { texts.append(MapLinkParser.boundedShareText(text)) }
            if let last = texts.last, SharedText.isPlaceOrInvitation(last) { break }
        }
        guard let text = SharedText.pick(from: texts) else { return status.result = .noLocation }
        status.result = switch ShareInbox().put(text) {
        case .kept: .sent
        case .onlyForNow: .sentForNow
        case nil: .failed
        }
    }

    /// Not with `loadObject`, which fails on a plain string from the share sheet.
    private static func text(from provider: NSItemProvider) async -> String? {
        for type in [UTType.url, .plainText] where provider.hasItemConformingToTypeIdentifier(type.identifier) {
            let text: String? = await withCheckedContinuation { continuation in
                provider.loadItem(forTypeIdentifier: type.identifier) { item, _ in
                    let text: String? = switch item {
                    // A file is worth reading only as text, and may be gone after this.
                    case let url as URL where url.isFileURL: type == .plainText ? SharedText.read(url) : nil
                    case let url as URL: url.absoluteString
                    case let text as String: text
                    case let data as Data: String(data: data, encoding: .utf8)
                    default: nil
                    }
                    continuation.resume(returning: text)
                }
            }
            if let text { return text }
        }
        return nil
    }
}

@MainActor
@Observable
final class ShareStatus {
    enum Result { case working, sent, sentForNow, noLocation, failed }
    var result = Result.working
}

struct ShareView: View {
    let status: ShareStatus
    let done: () -> Void

    var body: some View {
        VStack(spacing: 16) {
            switch status.result {
            case .working:
                ProgressView("Reading location…")
            case .sent, .sentForNow:
                Image(systemName: "checkmark.circle.fill").font(.system(size: 56)).foregroundStyle(.green)
                Text("Sent to ClusterNav").font(.title2.weight(.semibold))
                Text(status.result == .sent ? "You'll see it when you open ClusterNav."
                     : "Open ClusterNav soon to keep it: until the app opens, a phone restart can lose it.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
            case .failed:
                Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 56)).foregroundStyle(.orange)
                Text("Couldn't hand it to ClusterNav").font(.title2.weight(.semibold))
                Text("Copy the link and paste it in ClusterNav instead.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
            case .noLocation:
                Image(systemName: "mappin.slash").font(.system(size: 56)).foregroundStyle(.orange)
                Text("No location found").font(.title2.weight(.semibold))
                Text("Share a place from a maps app, or a message with a map link.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
            }
            Button("Done", action: done)
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .padding(.top, 8)
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
    }
}
