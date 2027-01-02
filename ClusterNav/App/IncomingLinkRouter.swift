import Foundation
import Observation
import RideCore

/// Takes in places and links that were shared, pasted or opened: into the inbox first, and from there to the
/// confirmation screen once that is free.
@MainActor
@Observable
final class IncomingLinkRouter {
    static let messageLifetime: Duration = .seconds(10)
    private static let opening = "Opening shared link…"

    /// What became of a shared or pasted link. The list of destinations keeps it on screen; over a route or a
    /// ride it goes away by itself.
    var message: String? {
        didSet {
            messageTimer?.cancel()
            guard let message, message != Self.opening, !staysOnScreen() else { return }
            messageTimer = timers.schedule(after: Self.messageLifetime) { [weak self] in self?.message = nil }
        }
    }
    /// Follows a short link to its map page.
    @ObservationIgnored var expand: (URL) async -> URL? = { await LinkExpander.expand($0) }
    @ObservationIgnored var staysOnScreen: () -> Bool = { true }
    /// A destination can be confirmed now.
    @ObservationIgnored var canOpen: () -> Bool = { false }
    @ObservationIgnored var isRiding: () -> Bool = { false }
    /// True for an invitation to a group, which isn't a destination.
    @ObservationIgnored var opensGroup: (String) -> Bool = { _ in false }
    @ObservationIgnored var onOpen: ((IncomingDestination, Coordinate) -> Void)?

    @ObservationIgnored private let inbox: IncomingInbox
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private var messageTimer: TimerToken?
    @ObservationIgnored private var expanding: Set<UUID> = []
    /// The link opened last: only that one may say what became of it.
    @ObservationIgnored private var latest: UUID?

    init(inbox: IncomingInbox, clock: RideClock, timers: RideTimers) {
        self.inbox = inbox
        self.clock = clock
        self.timers = timers
    }

    /// Text or a link from the Share extension, the clipboard or an n250ride:// URL.
    /// It is saved to the inbox first; it opens straight away only between rides.
    @discardableResult
    func receive(_ text: String) -> Bool {
        receive(text, fromHandoff: false)
    }

    private func receive(_ text: String, fromHandoff: Bool) -> Bool {
        if opensGroup(text) { return true }
        let added: IncomingInbox.AddResult
        switch MapLinkParser.parse(text) {
        case .place(let coordinate, let name):
            added = inbox.add(coordinate: coordinate, label: name ?? "", link: nil, now: clock.wallNow)
        case .needsExpansion(let url):
            added = inbox.add(coordinate: nil, label: "", link: url.absoluteString, now: clock.wallNow)
        case nil:
            message = "No location found in what was shared."
            return fromHandoff
        }
        switch added {
        case .added(let id), .duplicate(let id):
            openOrKeep(id)
            return true
        case .full:
            message = "Ten destinations are already waiting. Remove one first."
        case .tooLarge:
            message = "That link is too long to keep."
            return fromHandoff
        case .storageFailed:
            message = "Couldn't save that destination on this phone."
        }
        return false
    }

    /// From one of the app's own links.
    func receive(_ coordinate: Coordinate, label: String) {
        switch inbox.add(coordinate: coordinate, label: label, link: nil, now: clock.wallNow) {
        case .added(let id), .duplicate(let id): openOrKeep(id)
        case .full: message = "Ten destinations are already waiting. Remove one first."
        default: message = "Couldn't save that destination on this phone."
        }
    }

    /// Copies the Share extension's hand-off into the inbox, then clears it.
    func collect(from handoff: ShareInbox) {
        var handled: Set<String> = []
        for text in handoff.peek() where !handled.contains(text) {
            if receive(text, fromHandoff: true) { handled.insert(text) }
        }
        handoff.discard(handled)
    }

    private func openOrKeep(_ id: UUID) {
        if canOpen() { return open(id) }
        message = isRiding() ? "Destination saved. It's waiting in the ride details."
            : "Destination saved. Open it from the Ride screen when you're ready."
    }

    /// Opens a waiting destination in the confirmation screen, resolving a short link first.
    func open(_ id: UUID) {
        guard canOpen(), let item = inbox.item(id) else { return }
        if let coordinate = item.coordinate {
            message = nil
            inbox.setStatus(id, .reserved)
            onOpen?(item, coordinate)
            return
        }
        guard let link = item.link.flatMap(URL.init(string:)) else {
            inbox.setStatus(id, .failed("No location in this link."))
            return
        }
        latest = id
        message = Self.opening
        guard expanding.insert(id).inserted else { return }
        Task { [weak self] in
            let expanded = await self?.expand(link)
            guard let self else { return }
            expanding.remove(id)
            let ownsMessage = latest == id && message == Self.opening
            if latest == id { latest = nil }
            if ownsMessage { message = nil }
            guard inbox.item(id) != nil else { return }
            if let expanded, case .place(let coordinate, let name) = MapLinkParser.parse(url: expanded) {
                // Reopen only once the resolved place is stored; otherwise the link would be expanded again.
                guard inbox.resolve(id, coordinate: coordinate, label: name) else {
                    if ownsMessage { message = "Found the place, but couldn't save it on this phone. Try again later." }
                    return
                }
                if ownsMessage && canOpen() { open(id) }
            } else {
                inbox.setStatus(id, .failed("Couldn't read a location from that link. Short links need a connection."))
                if ownsMessage { message = "Couldn't read a location from that link. Short links need a connection." }
            }
        }
    }
}
