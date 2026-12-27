import Foundation

/// A rider's logical journey. Survives an intermediate stop and an explicit resume;
/// each running leg still gets its own `SessionID`.
public struct RideID: Sendable, Hashable, Codable, CustomStringConvertible {
    public let raw: UUID

    public init(_ raw: UUID = UUID()) {
        self.raw = raw
    }

    public var description: String { raw.uuidString }
}

/// Where a destination came from. Kept through confirmation so storage decisions
/// can depend on it.
public enum DestinationProvenance: String, Sendable, Codable, CaseIterable {
    case manual, saved, shared, mapSelection, searchResult, unknown
}

public struct RideDestination: Sendable, Hashable, Codable {
    public static let maxLabelLength = 60

    public let id: UUID
    public let coordinate: Coordinate
    public let label: String
    public let provenance: DestinationProvenance

    public init(id: UUID = UUID(), coordinate: Coordinate, label: String, provenance: DestinationProvenance) {
        self.id = id
        self.coordinate = coordinate
        self.label = Self.cleaned(label)
        self.provenance = provenance
    }

    public static func cleaned(_ label: String) -> String {
        // Trimmed again, or one cut off after a space would come back from the disk as another label.
        String(label.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxLabelLength)).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private enum CodingKeys: String, CodingKey { case id, coordinate, label, provenance }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let label = try c.decode(String.self, forKey: .label)
        guard label.count <= Self.maxLabelLength else {
            throw DecodingError.dataCorruptedError(forKey: .label, in: c, debugDescription: "label too long")
        }
        self.init(id: try c.decode(UUID.self, forKey: .id), coordinate: try c.decode(Coordinate.self, forKey: .coordinate),
                  label: label, provenance: try c.decode(DestinationProvenance.self, forKey: .provenance))
    }
}

/// A final destination and the stops still ahead, in riding order. The first stop is the
/// one being ridden to or stood at; a stop is dropped once the rider moves on from it.
public struct Itinerary: Sendable, Hashable, Codable {
    public static let maxStops = 8

    public private(set) var stops: [RideDestination]
    public var final: RideDestination

    public var stop: RideDestination? { stops.first }
    public var isFull: Bool { stops.count >= Self.maxStops }

    public init(final: RideDestination, stops: [RideDestination] = []) {
        self.final = final
        self.stops = Array(stops.prefix(Self.maxStops))
    }

    mutating func insertNext(_ stop: RideDestination) {
        stops.insert(stop, at: 0)
    }

    mutating func dropFirstStop() {
        if !stops.isEmpty { stops.removeFirst() }
    }

    mutating func dropAllStops() {
        stops = []
    }

    private enum CodingKeys: String, CodingKey { case stops, stop, final }

    /// Records written before a trip could have several stops hold a single `stop`.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let stops = try c.decodeIfPresent([RideDestination].self, forKey: .stops)
            ?? c.decodeIfPresent(RideDestination.self, forKey: .stop).map { [$0] } ?? []
        guard stops.count <= Self.maxStops else {
            throw DecodingError.dataCorruptedError(forKey: .stops, in: c, debugDescription: "too many stops")
        }
        self.init(final: try c.decode(RideDestination.self, forKey: .final), stops: stops)
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(stops, forKey: .stops)
        try c.encode(final, forKey: .final)
    }
}

public enum LegPhase: String, Sendable, Hashable, Codable {
    case toStop, atStop, toFinal
}

/// A route from the rider's own library, ridden along its line instead of a calculated one.
public struct SavedRouteRef: Sendable, Hashable, Codable {
    public let id: UUID
    public let reversed: Bool

    public init(id: UUID, reversed: Bool = false) {
        self.id = id
        self.reversed = reversed
    }
}

/// The durable intent of one journey: which itinerary, which leg, which preferences.
public struct RideContext: Sendable, Hashable, Codable {
    public let id: RideID
    public private(set) var itinerary: Itinerary
    public private(set) var phase: LegPhase
    public var preferences: RoutePreferences
    /// Followed on the leg to the final destination. Legs to a stop are calculated.
    public let savedRoute: SavedRouteRef?

    public init?(id: RideID = RideID(), itinerary: Itinerary, phase: LegPhase? = nil,
                 preferences: RoutePreferences = RoutePreferences(), savedRoute: SavedRouteRef? = nil) {
        let phase = phase ?? (itinerary.stop == nil ? .toFinal : .toStop)
        guard Self.isValid(phase, itinerary) else { return nil }
        self.id = id
        self.itinerary = itinerary
        if phase == .toFinal { self.itinerary.dropAllStops() }
        self.phase = phase
        self.preferences = preferences
        self.savedRoute = savedRoute
    }

    static func isValid(_ phase: LegPhase, _ itinerary: Itinerary) -> Bool {
        phase == .toFinal || itinerary.stop != nil
    }

    /// The destination of the leg being ridden or about to be ridden.
    public var activeTarget: RideDestination {
        switch phase {
        case .toStop: itinerary.stop ?? itinerary.final
        case .atStop: itinerary.stops.dropFirst().first ?? itinerary.final
        case .toFinal: itinerary.final
        }
    }

    public var isFinalLeg: Bool { phase == .toFinal }

    mutating func arriveAtStop() {
        phase = .atStop
    }

    mutating func leaveStopBehind() {
        itinerary.dropFirstStop()
        phase = itinerary.stop == nil ? .toFinal : .toStop
    }

    mutating func goFirst(to stop: RideDestination) {
        itinerary.insertNext(stop)
        phase = .toStop
    }

    private enum CodingKeys: String, CodingKey { case id, itinerary, phase, preferences, savedRoute }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let itinerary = try c.decode(Itinerary.self, forKey: .itinerary)
        let phase = try c.decode(LegPhase.self, forKey: .phase)
        guard let context = RideContext(id: try c.decode(RideID.self, forKey: .id), itinerary: itinerary, phase: phase,
                                        preferences: try c.decode(RoutePreferences.self, forKey: .preferences),
                                        savedRoute: try c.decodeIfPresent(SavedRouteRef.self, forKey: .savedRoute)) else {
            throw DecodingError.dataCorruptedError(forKey: .phase, in: c, debugDescription: "phase needs a stop")
        }
        self = context
    }
}
