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
        var failedToRead = false
        for provider in providers.prefix(Self.maxProviders) {
            let (representations, failed) = await Self.text(from: provider)
            guard !Task.isCancelled else { return }
            failedToRead = failedToRead || failed
            texts.append(contentsOf: representations)
            if let last = texts.last, SharedText.isPlaceOrInvitation(last) { break }
        }
        guard let text = SharedText.pick(from: texts) else { return status.result = failedToRead ? .unreadable : .noLocation }
        status.result = switch ShareInbox().put(text) {
        case .kept: .sent
        case .onlyForNow: .sentForNow
        case nil: .failed
        }
    }

    /// Not with `loadObject`, which fails on a plain string from the share sheet.
    private static func text(from provider: NSItemProvider) async -> ([String], Bool) {
        var texts: [String] = []
        var failed = false
        for type in [UTType.url, .plainText] where provider.hasItemConformingToTypeIdentifier(type.identifier) {
            let (text, unreadable): (String?, Bool) = await withCheckedContinuation { continuation in
                provider.loadItem(forTypeIdentifier: type.identifier) { item, error in
                    let text: String? = switch item {
                    // A file is worth reading only as text, and may be gone after this.
                    case let url as URL where url.isFileURL: type == .plainText ? SharedText.read(url) : nil
                    case let url as URL: url.absoluteString
                    case let text as String: text
                    case let data as Data: String(data: data, encoding: .utf8)
                    default: nil
                    }
                    continuation.resume(returning: (text, error != nil || text == nil))
                }
            }
            guard !Task.isCancelled else { break }
            if let text {
                let bounded = MapLinkParser.boundedShareText(text)
                texts.append(bounded)
                if SharedText.isPlaceOrInvitation(bounded) { break }
            }
            failed = failed || unreadable
        }
        return (texts, failed && texts.isEmpty)
    }
}

@MainActor
@Observable
final class ShareStatus {
    enum Result { case working, sent, sentForNow, noLocation, unreadable, failed }
    var result = Result.working
}

struct ShareView: View {
    let status: ShareStatus
    let done: () -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                switch status.result {
                case .working:
                    ProgressView("Reading shared place…")
                case .sent:
                    Image(systemName: "checkmark.circle.fill").font(.system(size: 56)).foregroundStyle(.green)
                    Text("Saved for ClusterNav").font(.title2.weight(.semibold))
                    Text("Open ClusterNav when parked.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                case .sentForNow:
                    Image(systemName: "checkmark.circle.fill").font(.system(size: 56)).foregroundStyle(.green)
                    Text("Saved temporarily").font(.title2.weight(.semibold))
                    Text("Open ClusterNav now to keep this; iOS may remove it.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)
                case .failed:
                    Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 56)).foregroundStyle(.orange)
                    Text("Couldn't save this place").font(.title2.weight(.semibold))
                    Text("Open ClusterNav and clear waiting places, or copy the link and try again.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                case .noLocation:
                    Image(systemName: "mappin.slash").font(.system(size: 56)).foregroundStyle(.orange)
                    Text("No supported place found").font(.title2.weight(.semibold))
                    Text("Copy a map link or coordinates and paste them in ClusterNav.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                case .unreadable:
                    Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 56)).foregroundStyle(.orange)
                    Text("Couldn't read this item").font(.title2.weight(.semibold))
                    Text("Try sharing again or copy the link.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.secondary)
                }
                Button("Done", action: done)
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .padding(.top, 8)
            }
            .padding(32)
            .frame(maxWidth: .infinity)
        }
        .background(Color(.systemBackground))
    }
}
