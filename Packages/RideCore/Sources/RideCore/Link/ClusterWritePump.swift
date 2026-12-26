public enum ClusterChannel: Sendable, Hashable {
    case navigation
    case status
}

/// The CoreBluetooth side of a write, abstracted so the pump runs against fakes.
public protocol ClusterWriteTransport: AnyObject {
    func maximumWriteLength(for mode: WriteMode) -> Int
    var canSendWriteWithoutResponse: Bool { get }
    func write(_ bytes: [UInt8], to channel: ClusterChannel, mode: WriteMode)
}

public enum ClusterWriteEvent: Sendable, Equatable {
    case rejectedTooLarge(ClusterChannel, size: Int, maximum: Int)
    case failed(ClusterChannel)
    case timedOut(ClusterChannel)
    /// The cluster acknowledged a clear frame (response writes only).
    case clearAcknowledged
    /// A clear frame was handed to the stack without acknowledgement.
    case clearHandedOff
    /// Too many consecutive navigation failures; the link owner should reconnect.
    case unhealthy(consecutiveFailures: Int)
}

/// Serializes writes to the cluster with latest-value semantics.
///
/// - At most one acknowledged write is outstanding; the next waits for completion.
/// - Without-response writes honour the transport's readiness flag.
/// - Navigation keeps only the newest pending frame; a clear supersedes it and is
///   always sent before any newer frame. Status keeps only the newest packet.
/// - Packets handed over together are one unit: the first that is sent brings the rest along,
///   nothing goes between them, and a newer unit replaces only one that hasn't begun. Only a
///   clear cuts one off, because what it would still draw is already wrong.
/// - A clear of several packets is acknowledged only when the last one is.
/// - Nothing is fragmented: a payload above the write limit is rejected, together with its unit.
/// - A channel that takes no writes for the length of a write timeout counts as timed out too.
/// - `reset()` on link loss purges everything; a clear is never reported delivered
///   unless the cluster acknowledged it on the current link.
/// - A clear that fails is sent again unless newer guidance replaced it; repeated
///   failures end in `.unhealthy`, and the owner reconnects.
/// - After an acknowledged write times out, which answer belongs to which write is
///   no longer knowable: the pump stalls (sends nothing more, credits no answer)
///   and the owner retires the link. The new link clears before anything else.
/// - `clearAcknowledged` is reported only for the latest clear: an answer for a
///   clear that a newer clear already superseded proves nothing.
public final class ClusterWritePump {
    public var onEvent: ((ClusterWriteEvent) -> Void)?
    /// Called whenever a write completed or more writes became possible, so the
    /// owner can reschedule its next deadline.
    public var onProgress: (() -> Void)?
    /// True while another owner (the bench console) is waiting for an answer on that
    /// channel: the pump writes nothing there until it is released, so answers never interleave.
    public var isChannelHeld: ((ClusterChannel) -> Bool)?

    private let transport: ClusterWriteTransport
    private let clock: RideClock
    private let navigationMode: WriteMode
    private let statusMode: WriteMode?
    private let writeTimeout: Duration
    private let unhealthyThreshold: Int

    private var pendingClear = false
    private var pendingNavigation: [[UInt8]]?
    /// The rest of a unit that has begun.
    private var continuation: (packets: ArraySlice<[UInt8]>, isClear: Bool)?
    /// Greetings and pairing: each goes out once, in order, ahead of everything else.
    private var pendingSetup: [[UInt8]] = []
    private var pendingKeepalive: [UInt8]?
    private let clearPackets: [[UInt8]]
    private let numbered: (([UInt8], Int) -> [UInt8])?
    private var sentPackets = 0
    private var pendingStatus: [UInt8]?
    private var inFlight: (channel: ClusterChannel, isClear: Bool, endsClear: Bool, startedAt: MonotonicInstant)?
    /// Since when something has been waiting for a channel that isn't ready for writes without an answer.
    private var blocked: (channel: ClusterChannel, since: MonotonicInstant)?
    private var lastServed: ClusterChannel?
    private var consecutiveFailures = 0
    /// Set by a write timeout; the link must be replaced.
    public private(set) var stalled = false

    public init(
        transport: ClusterWriteTransport,
        clock: RideClock,
        link: ClusterLinkInfo,
        writeTimeout: Duration = .seconds(3),
        unhealthyThreshold: Int = 3,
        clear: [[UInt8]] = [TbtFrame.stop()],
        numbered: (([UInt8], Int) -> [UInt8])? = nil
    ) {
        self.numbered = numbered
        clearPackets = clear
        self.transport = transport
        self.clock = clock
        self.navigationMode = link.navigationWriteMode
        self.statusMode = link.statusWriteMode
        self.writeTimeout = writeTimeout
        self.unhealthyThreshold = unhealthyThreshold
    }

    public var isIdle: Bool {
        inFlight == nil && !pendingClear && pendingNavigation == nil && pendingStatus == nil && continuation == nil
            && pendingSetup.isEmpty && pendingKeepalive == nil
    }

    /// When the outstanding write, or the wait for a channel, times out.
    public var nextDeadline: MonotonicInstant? {
        stalled ? nil : [inFlight?.startedAt, blocked?.since].compactMap { $0 }.min().map { $0 + writeTimeout }
    }

    /// The unit handed over last hasn't begun, so a newer one takes its place.
    public var isNavigationWaiting: Bool { pendingNavigation != nil }

    public var clearPacketCount: Int { clearPackets.count }

    public var hasWriteInFlight: Bool { inFlight != nil }

    /// The channel whose acknowledged write is outstanding, if any.
    public var inFlightChannel: ClusterChannel? { inFlight?.channel }

    public func submitNavigation(_ frame: [UInt8]) { submitNavigation([frame]) }

    /// `packets` belong together, see above.
    public func submitNavigation(_ packets: [[UInt8]]) {
        guard !packets.isEmpty else { return }
        pendingNavigation = packets
        pump()
    }

    public func submitSetup(_ packets: [[UInt8]]) {
        pendingSetup += packets
        pump()
    }

    /// Only the newest waits.
    public func submitKeepalive(_ packet: [UInt8]) {
        pendingKeepalive = packet
        pump()
    }

    public func submitClear() {
        pendingNavigation = nil
        continuation = nil
        pendingClear = true
        pump()
    }

    /// Ignored when the cluster exposes no writable status characteristic.
    public func submitStatus(_ packet: [UInt8]) {
        guard statusMode != nil else { return }
        pendingStatus = packet
        pump()
    }

    /// Completion of an acknowledged write on the current link.
    public func didCompleteWrite(on channel: ClusterChannel, success: Bool) {
        guard !stalled, let current = inFlight, current.channel == channel else { return }
        inFlight = nil
        if success {
            if channel == .navigation { consecutiveFailures = 0 }
            if current.endsClear, !pendingClear { onEvent?(.clearAcknowledged) }
        } else {
            continuation = nil
            retryIfClear(current.isClear)
            recordFailure(.failed(channel), on: channel)
        }
        pump()
        onProgress?()
    }

    /// CoreBluetooth signalled readiness for more without-response writes.
    public func transportReadyForWriteWithoutResponse() {
        pump()
        onProgress?()
    }

    /// Drops an app status packet that hasn't been written yet (one already in flight can't be recalled).
    public func discardPendingStatus() {
        pendingStatus = nil
    }

    /// Another owner's write on a channel was answered: queued work may go now.
    public func channelReleased() {
        pump()
        onProgress?()
    }

    /// Times out a stuck write; call periodically.
    public func tick() {
        guard !stalled else { return }
        if inFlight == nil, blocked != nil { pump() }
        if let blocked, clock.now.duration(since: blocked.since) >= writeTimeout {
            self.blocked = nil
            stalled = true
            return recordFailure(.timedOut(blocked.channel), on: blocked.channel)
        }
        guard let current = inFlight, clock.now.duration(since: current.startedAt) >= writeTimeout else { return }
        inFlight = nil
        continuation = nil
        stalled = true
        retryIfClear(current.isClear)
        recordFailure(.timedOut(current.channel), on: current.channel)
    }

    /// Link lost: drop all queued and in-flight work. Late completions are ignored.
    public func reset() {
        pendingClear = false
        pendingNavigation = nil
        pendingStatus = nil
        continuation = nil
        pendingSetup = []
        pendingKeepalive = nil
        inFlight = nil
        blocked = nil
        lastServed = nil
        consecutiveFailures = 0
        stalled = true
    }

    private func retryIfClear(_ isClear: Bool) {
        if isClear, pendingNavigation == nil { pendingClear = true }
    }

    private func recordFailure(_ event: ClusterWriteEvent, on channel: ClusterChannel) {
        guard channel == .navigation else { onEvent?(event); return }
        consecutiveFailures += 1
        onEvent?(event)
        if consecutiveFailures == unhealthyThreshold {
            onEvent?(.unhealthy(consecutiveFailures: consecutiveFailures))
        }
    }

    private func mode(_ channel: ClusterChannel) -> WriteMode { channel == .navigation ? navigationMode : (statusMode ?? .withResponse) }

    private func isReady(_ channel: ClusterChannel) -> Bool {
        mode(channel) == .withResponse || transport.canSendWriteWithoutResponse
    }

    private func pump() {
        defer { noteBlocked() }
        while !stalled, inFlight == nil, let next = nextWrite() {
            let mode = mode(next.channel), unit = next.kind == .main ? unit(next) : [next.bytes]
            take(next)
            let maximum = transport.maximumWriteLength(for: mode)
            if let size = unit.map(\.count).max(), size > maximum {
                if next.channel == .navigation { continuation = nil }
                onEvent?(.rejectedTooLarge(next.channel, size: size, maximum: maximum))
                continue
            }
            lastServed = next.channel
            transport.write(numbered?(next.bytes, sentPackets) ?? next.bytes, to: next.channel, mode: mode)
            sentPackets += 1
            if mode == .withResponse {
                inFlight = (next.channel, next.isClear, next.isClear && continuation == nil, clock.now)
            } else if next.isClear, continuation == nil {
                onEvent?(.clearHandedOff)
            }
        }
    }

    /// Work that waits only for its channel to become ready.
    private func noteBlocked() {
        let waiting: ClusterChannel? = if stalled || inFlight != nil { nil }
            else if !isReady(.navigation), !(isChannelHeld?(.navigation) ?? false), hasNavigationWork { .navigation }
            else if !isReady(.status), !(isChannelHeld?(.status) ?? false), pendingStatus != nil { .status }
            else { nil }
        blocked = waiting.map { channel in blocked.flatMap { $0.channel == channel ? $0 : nil } ?? (channel, clock.now) }
    }

    private var hasNavigationWork: Bool {
        continuation != nil || !pendingSetup.isEmpty || pendingClear || pendingKeepalive != nil || pendingNavigation != nil
    }

    private func unit(_ write: Write) -> [[UInt8]] {
        write.channel == .status ? [write.bytes] : write.isClear ? clearPackets : pendingNavigation ?? []
    }

    private struct Write {
        var channel: ClusterChannel
        var bytes: [UInt8]
        var isClear: Bool
        var kind = Kind.main
        enum Kind { case main, rest, setup, keepalive }
    }

    private func nextWrite() -> Write? {
        let navigationHeld = (isChannelHeld?(.navigation) ?? false) || !isReady(.navigation)
        let statusHeld = (isChannelHeld?(.status) ?? false) || !isReady(.status)
        if !navigationHeld {
            if let continuation, let bytes = continuation.packets.first {
                return Write(channel: .navigation, bytes: bytes, isClear: continuation.isClear, kind: .rest)
            }
            if let bytes = pendingSetup.first { return Write(channel: .navigation, bytes: bytes, isClear: false, kind: .setup) }
        }
        if pendingClear {
            if !navigationHeld, let bytes = clearPackets.first { return Write(channel: .navigation, bytes: bytes, isClear: true) }
            // Nothing newer may overtake a waiting clear on navigation; status can still go.
            return statusHeld ? nil : pendingStatus.map { Write(channel: .status, bytes: $0, isClear: false) }
        }
        let status = statusHeld ? nil : pendingStatus.map { Write(channel: .status, bytes: $0, isClear: false) }
        if !navigationHeld, let pendingKeepalive {
            return Write(channel: .navigation, bytes: pendingKeepalive, isClear: false, kind: .keepalive)
        }
        let navigation = navigationHeld ? nil : pendingNavigation?.first.map { Write(channel: .navigation, bytes: $0, isClear: false) }
        // Alternate when both are waiting so a steady navigation stream cannot starve status.
        if let status, navigation == nil || lastServed == .navigation { return status }
        return navigation
    }

    private func take(_ write: Write) {
        switch write.kind {
        case .setup:
            pendingSetup.removeFirst()
            return
        case .keepalive:
            pendingKeepalive = nil
            return
        case .rest:
            continuation = continuation.flatMap { $0.packets.count > 1 ? ($0.packets.dropFirst(), $0.isClear) : nil }
            return
        case .main:
            break
        }
        switch write.channel {
        case .navigation:
            let unit = write.isClear ? clearPackets : pendingNavigation ?? []
            continuation = unit.count > 1 ? (unit.dropFirst(), write.isClear) : nil
            if write.isClear { pendingClear = false } else { pendingNavigation = nil }
        case .status: pendingStatus = nil
        }
    }
}
